package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.text.Layout;
import android.text.Spannable;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.text.style.URLSpan;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.PagerSnapHelper;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.DownloadController;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.browser.Browser;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.TigiHeart;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeDescription;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.Reactions.ReactionsEffectOverlay;
import org.telegram.ui.Components.Reactions.ReactionsLayoutInBubble;
import org.telegram.ui.Components.ReactionsContainerLayout;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.URLSpanNoUnderline;
import org.telegram.ui.Components.URLSpanUserMention;
import org.telegram.ui.PhotoViewer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

/**
 * Shared base of the Tigi Instagram-style feeds (Home and a single channel):
 * post cards, photo carousel, hearts, the full Telegram reaction picker and long captions.
 */
public abstract class TigiFeedBase extends BaseFragment implements NotificationCenter.NotificationCenterDelegate {

    private static final int CAPTION_LINES = 3;

    protected static class FeedPost {
        TLRPC.Chat chat;
        TLRPC.User author;
        final ArrayList<MessageObject> messages = new ArrayList<>();
        final ArrayList<MessageObject> media = new ArrayList<>();
        CharSequence text;
        // a post the cards can't show (voice, file, poll, sticker...): a short label and a "View in chat" button
        CharSequence fallback;
        int date;
        long groupId;
        // a sponsored message (Telegram's channel ads): its own card, no reactions or menu actions
        boolean sponsored;
        // "See more" opened the whole text inside the card; kept while the card scrolls out and back
        boolean captionExpanded;

        MessageObject primary() {
            return messages.get(0);
        }

        boolean isValid() {
            return !messages.isEmpty() && (sponsored || !media.isEmpty() || !TextUtils.isEmpty(text) || !TextUtils.isEmpty(fallback) || hasAttachment());
        }

        /** A sticker, big emoji, poll, audio, file or link the card draws itself. */
        boolean hasAttachment() {
            for (int i = 0; i < messages.size(); i++) {
                if (TigiAttachmentView.kindOf(messages.get(i)) != TigiAttachmentView.KIND_NONE) {
                    return true;
                }
            }
            return false;
        }
    }

    protected final ArrayList<FeedPost> posts = new ArrayList<>();
    protected RecyclerListView listView;
    protected LinearLayoutManager layoutManager;
    protected FeedAdapter adapter;
    protected TextView emptyView;
    protected TigiShimmerView shimmerView;
    protected boolean hasMainTabs;

    private FrameLayout overlay;
    private FrameLayout rootView;
    protected TigiInlinePlayer inlinePlayer;
    private boolean paused = true;
    private ReactionsContainerLayout pickerLayout;
    // Telegram's reaction overlay centres its effect on a view of this size (dp)
    private static final int REACTION_ANCHOR_SIZE = 14;
    // Longer than Telegram's short reaction animation, which ends by itself
    private static final long REACTION_EFFECT_MS = 3000;
    private View reactionAnchor;
    private android.view.ViewTreeObserver.OnPreDrawListener anchorFollower;
    private View pickerScrim;
    // How long the reaction bar waits for the channel's allowed reactions before opening anyway
    private static final long PICKER_INFO_WAIT_MS = 1500;
    private FeedPost pendingPickerPost;
    private float pendingPickerX;
    private float pendingPickerY;
    private View pendingPickerAnchor;

    protected TigiFeedBase(Bundle args) {
        super(args);
    }

    /* to implement */

    protected abstract View createHeaderView(Context context);

    protected abstract boolean isLoadingPosts();

    protected void onNearEnd() {
    }

    /**
     * True when the header floats over the list and scrolls away with it (Instagram's Home): the list then runs
     * under the header and gets the header's height as top padding; onListScrolled moves the header.
     */
    protected boolean headerScrollsWithList() {
        return false;
    }

    /** dy of every list scroll, for screens whose header scrolls with the list. */
    protected void onListScrolled(int dy) {
    }

    /** How far the list is scrolled from its very top, or Integer.MAX_VALUE once the first card is off screen. */
    protected int listScrollFromTop() {
        if (listView == null || layoutManager == null) {
            return 0;
        }
        if (layoutManager.findFirstVisibleItemPosition() > 0) {
            return Integer.MAX_VALUE;
        }
        final View first = layoutManager.findViewByPosition(0);
        if (first == null) {
            return posts.isEmpty() ? 0 : Integer.MAX_VALUE;
        }
        return Math.max(0, listView.getPaddingTop() - first.getTop());
    }

    protected int bottomPadding() {
        return hasMainTabs ? TigiNavigation.tabsBottomSpace() + dp(32) : dp(24) + AndroidUtilities.navigationBarHeight;
    }

    /** The avatar or name on a card: the person who posted (groups) or the channel. */
    protected void onHeaderClicked(FeedPost post) {
        if (post == null || post.chat == null) {
            return;
        }
        if (post.author != null) {
            TigiNavigation.openProfile(this, post.author.id);
        } else {
            TigiNavigation.openProfile(this, -post.chat.id);
        }
    }

    /** A plain tap on a card. mediaIndex is the photo that was tapped, or -1 for the rest of the card. */
    protected void onPostTapped(FeedPost post, int mediaIndex) {
        // a post with text opens on its own page (media on top, the whole text under it); media-only posts and
        // taps inside that page open the media full screen
        if (!(this instanceof TigiPostActivity) && post != null && !post.sponsored && !TextUtils.isEmpty(post.text)) {
            presentFragment(new TigiPostActivity(post));
            return;
        }
        if (mediaIndex >= 0) {
            openMediaViewer(post, mediaIndex);
        }
    }

    /** The post page shows every caption in full. */
    protected boolean expandsCaptions() {
        return false;
    }

    /* view */

    @Override
    public boolean onFragmentCreate() {
        if (arguments != null) {
            hasMainTabs = arguments.getBoolean("hasMainTabs", false);
        }
        getNotificationCenter().addObserver(this, NotificationCenter.didUpdateReactions);
        getNotificationCenter().addObserver(this, NotificationCenter.messagesDeleted);
        getNotificationCenter().addObserver(this, NotificationCenter.didReceiveNewMessages);
        getNotificationCenter().addObserver(this, NotificationCenter.messageReceivedByServer);
        getNotificationCenter().addObserver(this, NotificationCenter.messageSendError);
        getNotificationCenter().addObserver(this, NotificationCenter.chatInfoDidLoad);
        return super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        getNotificationCenter().removeObserver(this, NotificationCenter.didUpdateReactions);
        getNotificationCenter().removeObserver(this, NotificationCenter.messagesDeleted);
        getNotificationCenter().removeObserver(this, NotificationCenter.didReceiveNewMessages);
        getNotificationCenter().removeObserver(this, NotificationCenter.messageReceivedByServer);
        getNotificationCenter().removeObserver(this, NotificationCenter.messageSendError);
        getNotificationCenter().removeObserver(this, NotificationCenter.chatInfoDidLoad);
        AndroidUtilities.cancelRunOnUIThread(showPendingPickerTask);
        if (inlinePlayer != null) {
            inlinePlayer.stop();
        }
        stopFollowingReaction();
        super.onFragmentDestroy();
    }

    @Override
    public void onPause() {
        super.onPause();
        paused = true;
        hideReactionPicker();
        if (inlinePlayer != null) {
            // nothing plays from a screen that is not visible (another screen on top, app in background, screen off)
            inlinePlayer.stop();
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        paused = false;
        if (inlinePlayer != null) {
            // the sound is one choice across Home, channel feeds and Reels
            inlinePlayer.syncMute();
        }
        if (listView != null) {
            listView.post(this::checkAutoplay);
        }
    }

    @Override
    public boolean onBackPressed(boolean invoked) {
        if (pickerLayout != null) {
            if (invoked) {
                hideReactionPicker();
            }
            return false;
        }
        return super.onBackPressed(invoked);
    }

    /** True once the fragment is gone; network callbacks must not touch views after that. */
    protected boolean isDead() {
        return isFinishing() || fragmentView == null || getParentActivity() == null;
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.chatInfoDidLoad) {
            final TLRPC.ChatFull full = (TLRPC.ChatFull) args[0];
            if (pendingPickerPost != null && full != null && pendingPickerPost.chat != null && full.id == pendingPickerPost.chat.id) {
                showPendingPicker();
            }
            return;
        }
        if (id == NotificationCenter.didUpdateReactions) {
            final long dialogId = (Long) args[0];
            final int msgId = (Integer) args[1];
            final FeedPost post = findPost(dialogId, msgId);
            if (post != null && args[2] instanceof TLRPC.TL_messageReactions) {
                MessageObject.updateReactions(post.primary().messageOwner, (TLRPC.TL_messageReactions) args[2]);
                refreshPost(post);
            }
        } else if (id == NotificationCenter.didReceiveNewMessages) {
            final boolean scheduled = (Boolean) args[2];
            final int mode = args.length > 3 && args[3] instanceof Integer ? (Integer) args[3] : 0;
            if (scheduled || mode != 0) {
                return;
            }
            onNewMessages((Long) args[0], (ArrayList<MessageObject>) args[1]);
        } else if (id == NotificationCenter.messageReceivedByServer || id == NotificationCenter.messageSendError) {
            // the message object is updated in place by SendMessagesHelper; only the card needs a redraw
            if (listView == null) {
                return;
            }
            for (int i = 0; i < listView.getChildCount(); i++) {
                final View child = listView.getChildAt(i);
                if (child instanceof FeedCell) {
                    ((FeedCell) child).bindStatus();
                }
            }
        } else if (id == NotificationCenter.messagesDeleted) {
            if ((Boolean) args[2]) {
                return; // scheduled
            }
            final ArrayList<Integer> ids = (ArrayList<Integer>) args[0];
            final long channelId = (Long) args[1];
            boolean changed = false;
            for (int i = posts.size() - 1; i >= 0; i--) {
                final FeedPost post = posts.get(i);
                if (post.chat == null || (channelId != 0 && post.chat.id != channelId)) {
                    continue;
                }
                for (int m = post.messages.size() - 1; m >= 0; m--) {
                    if (ids.contains(post.messages.get(m).getId())) {
                        post.media.remove(post.messages.get(m));
                        post.messages.remove(m);
                        changed = true;
                    }
                }
                if (!post.isValid()) {
                    posts.remove(i);
                }
            }
            if (changed) {
                notifyPostsChanged();
            }
        }
    }

    /** Whether a message that just arrived (or that the user just sent) belongs on this feed. */
    protected boolean acceptsNewMessage(long dialogId, MessageObject message) {
        return false;
    }

    private void onNewMessages(long dialogId, ArrayList<MessageObject> messages) {
        if (messages == null || messages.isEmpty() || dialogId >= 0 || adapter == null) {
            return;
        }
        final TLRPC.Chat chat = getMessagesController().getChat(-dialogId);
        if (chat == null) {
            return;
        }
        final ArrayList<FeedPost> added = new ArrayList<>();
        // oldest first, so album photos keep their order
        for (int i = messages.size() - 1; i >= 0; i--) {
            final MessageObject message = messages.get(i);
            if (message == null || message.messageOwner == null || message.messageOwner instanceof TLRPC.TL_messageService || !acceptsNewMessage(dialogId, message)) {
                continue;
            }
            if (findPostContaining(dialogId, message.getId()) != null) {
                continue;
            }
            final long groupId = message.getGroupId();
            FeedPost post = null;
            if (groupId != 0) {
                for (int p = 0; p < Math.min(posts.size(), 5) && post == null; p++) {
                    if (posts.get(p).groupId == groupId && posts.get(p).chat != null && posts.get(p).chat.id == chat.id) {
                        post = posts.get(p);
                    }
                }
                for (int p = 0; p < added.size() && post == null; p++) {
                    if (added.get(p).groupId == groupId) {
                        post = added.get(p);
                    }
                }
            }
            if (post == null) {
                post = new FeedPost();
                post.chat = chat;
                post.groupId = groupId;
                post.date = message.messageOwner.date;
                if (!chat.broadcast && message.messageOwner.from_id instanceof TLRPC.TL_peerUser) {
                    post.author = getMessagesController().getUser(message.messageOwner.from_id.user_id);
                }
                added.add(post);
            }
            post.messages.add(message);
            if (isCardMedia(message)) {
                post.media.add(message);
            }
            if (TextUtils.isEmpty(post.text)) {
                post.text = !TextUtils.isEmpty(message.caption) ? message.caption : (post.media.isEmpty() && !TextUtils.isEmpty(message.messageText) && describeUnsupported(message) == null && !TigiAttachmentView.isBigEmoji(message) ? message.messageText : null);
            }
            if (post.media.isEmpty() && post.fallback == null) {
                post.fallback = describeUnsupported(message);
            }
        }
        boolean atTop = layoutManager == null || layoutManager.findFirstVisibleItemPosition() <= 0;
        int insertedCount = 0;
        for (int i = added.size() - 1; i >= 0; i--) {
            final FeedPost post = added.get(i);
            if (post.isValid() || post.primary().isSending()) {
                posts.add(0, post);
                insertedCount++;
            }
        }
        if (insertedCount > 0) {
            if (inlineSlot() >= 0) {
                // the suggestions row sits between posts: its place moves too
                adapter.notifyDataSetChanged();
            } else {
                adapter.notifyItemRangeInserted(0, insertedCount);
            }
            if (atTop && listView != null) {
                listView.scrollToPosition(0);
            }
            updateEmptyView();
        } else {
            // photos added to an album card that is already shown
            adapter.notifyDataSetChanged();
        }
    }

    protected FeedPost findPostContaining(long dialogId, int msgId) {
        for (int i = 0; i < posts.size(); i++) {
            final FeedPost post = posts.get(i);
            if (post.chat == null || -post.chat.id != dialogId) {
                continue;
            }
            for (int m = 0; m < post.messages.size(); m++) {
                if (post.messages.get(m).getId() == msgId) {
                    return post;
                }
            }
        }
        return null;
    }

    /** Posts that are still uploading or failed; a reload must keep them, the server does not know them yet. */
    protected ArrayList<FeedPost> unsentPosts() {
        final ArrayList<FeedPost> out = new ArrayList<>();
        for (int i = 0; i < posts.size(); i++) {
            final FeedPost post = posts.get(i);
            if (!post.messages.isEmpty() && (post.primary().isSending() || post.primary().isSendError())) {
                out.add(post);
            }
        }
        return out;
    }

    protected FeedPost findPost(long dialogId, int msgId) {
        for (int i = 0; i < posts.size(); i++) {
            final FeedPost post = posts.get(i);
            if (post.chat != null && -post.chat.id == dialogId && !post.messages.isEmpty() && post.primary().getId() == msgId) {
                return post;
            }
        }
        return null;
    }

    /** Puts the header below the status bar using the real window insets (statusBarHeight can still be 0 here). */
    protected void applyTopInset(View header) {
        header.setPadding(header.getPaddingLeft(), AndroidUtilities.statusBarHeight, header.getPaddingRight(), header.getPaddingBottom());
        ViewCompat.setOnApplyWindowInsetsListener(header, (v, insets) -> {
            final Insets bars = insets.getInsets(WindowInsetsCompat.Type.statusBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(v.getPaddingLeft(), Math.max(bars.top, 0), v.getPaddingRight(), v.getPaddingBottom());
            return insets;
        });
    }

    @Override
    public View createView(Context context) {
        actionBar.setAddToContainer(false);

        final FrameLayout root = new FrameLayout(context);
        rootView = root;
        applyPageBackground(root);

        final boolean floatingHeader = headerScrollsWithList();
        final View header = createHeaderView(context);
        final LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        if (!floatingHeader) {
            content.addView(header, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        final FrameLayout body = new FrameLayout(context);
        content.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        listView = new RecyclerListView(context);
        layoutManager = new LinearLayoutManager(context);
        listView.setLayoutManager(layoutManager);
        listView.setClipToPadding(false);
        listView.setPadding(0, dp(5), 0, bottomPadding());
        adapter = new FeedAdapter();
        listView.setAdapter(adapter);
        inlinePlayer = new TigiInlinePlayer(currentAccount);
        listView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(RecyclerView recyclerView, int dx, int dy) {
                if (dy > 0 && layoutManager.findLastVisibleItemPosition() >= posts.size() - 3) {
                    onNearEnd();
                }
                onListScrolled(dy);
                stopIfScrolledAway();
            }

            @Override
            public void onScrollStateChanged(RecyclerView recyclerView, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    checkAutoplay();
                }
            }
        });
        body.addView(listView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        emptyView = new TextView(context);
        emptyView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        emptyView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(dp(32), 0, dp(32), 0);
        TigiLilac.decorateEmpty(emptyView);
        body.addView(emptyView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER));

        shimmerView = new TigiShimmerView(context, TigiShimmerView.STYLE_CARDS);
        shimmerView.setVisibility(View.GONE);
        body.addView(shimmerView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        root.addView(content, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        if (floatingHeader) {
            // over the list; the list starts below it and scrolls under it
            root.addView(header, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP));
            header.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                final int height = bottom - top;
                if (height != oldBottom - oldTop && listView != null) {
                    // not inside this layout pass
                    listView.post(() -> {
                        if (listView == null || listView.getPaddingTop() == height + dp(5)) {
                            return;
                        }
                        final boolean atTop = listScrollFromTop() == 0;
                        listView.setPadding(0, height + dp(5), 0, bottomPadding());
                        shimmerView.setTopPadding(height);
                        if (atTop) {
                            layoutManager.scrollToPositionWithOffset(0, 0);
                        }
                    });
                }
            });
        }

        installOverlay(root);

        updateEmptyView();
        fragmentView = root;
        return fragmentView;
    }

    /** The layer the reaction picker opens in; screens with their own layout call this on their root. */
    protected void installOverlay(FrameLayout root) {
        overlay = new FrameLayout(root.getContext());
        overlay.setVisibility(View.GONE);
        root.addView(overlay, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
    }

    /** Redraws everything after posts were added or removed. */
    protected void notifyPostsChanged() {
        if (listView != null && listView.getAdapter() != null) {
            listView.getAdapter().notifyDataSetChanged();
        }
        updateEmptyView();
    }

    @Override
    public ArrayList<ThemeDescription> getThemeDescriptions() {
        final ArrayList<ThemeDescription> list = new ArrayList<>();
        final ThemeDescription.ThemeDescriptionDelegate delegate = this::updateColors;
        list.add(new ThemeDescription(null, 0, null, null, null, delegate, Theme.key_windowBackgroundWhite));
        list.add(new ThemeDescription(null, 0, null, null, null, delegate, Theme.key_windowBackgroundGray));
        list.add(new ThemeDescription(null, 0, null, null, null, delegate, Theme.key_windowBackgroundWhiteBlackText));
        return list;
    }

    /** Re-applies theme colors after a theme or night mode switch. */
    /** Light: soft grey behind the cards. Dark: pure black like Instagram, the cards sit flat on it. */
    protected static int feedBackground() {
        return Theme.getColor(Theme.isCurrentThemeDark() ? Theme.key_windowBackgroundWhite : Theme.key_windowBackgroundGray);
    }

    /** The page behind the cards: Nilak Lilac when on, else the plain feed colour. */
    protected static void applyPageBackground(View view) {
        if (TigiLilac.on()) {
            view.setBackground(TigiLilac.page());
        } else {
            view.setBackgroundColor(feedBackground());
        }
    }

    protected static int cardColor() {
        return TigiLilac.on() ? TigiLilac.card() : Theme.getColor(Theme.key_windowBackgroundWhite);
    }

    protected static int cardRadius() {
        return TigiLilac.on() ? 22 : 18;
    }

    protected static int inkColor() {
        return TigiLilac.on() ? TigiLilac.ink() : Theme.getColor(Theme.key_windowBackgroundWhiteBlackText);
    }

    protected static int metaColor() {
        return TigiLilac.on() ? TigiLilac.meta() : Theme.getColor(Theme.key_windowBackgroundWhiteGrayText);
    }

    protected void updateColors() {
        if (rootView == null) {
            return;
        }
        applyPageBackground(rootView);
        if (emptyView != null) {
            emptyView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        }
        updateHeaderColors();
        if (listView != null) {
            for (int i = 0; i < listView.getChildCount(); i++) {
                final View child = listView.getChildAt(i);
                if (child instanceof FeedCell) {
                    ((FeedCell) child).updateColors();
                }
            }
            // cached cells were built with the old colors
            listView.getRecycledViewPool().clear();
        }
    }

    protected void updateHeaderColors() {
    }

    /** Nothing to show yet because the first posts are still on their way (skeleton cards instead of a message). */
    protected boolean isInitialLoading() {
        return isLoadingPosts();
    }

    protected void updateEmptyView() {
        if (emptyView == null) {
            return;
        }
        if (!posts.isEmpty()) {
            emptyView.setVisibility(View.GONE);
            if (shimmerView != null) {
                shimmerView.setVisibility(View.GONE);
            }
            return;
        }
        final boolean loadingNow = isInitialLoading();
        if (shimmerView != null) {
            shimmerView.setVisibility(loadingNow ? View.VISIBLE : View.GONE);
        }
        emptyView.setVisibility(loadingNow ? View.GONE : View.VISIBLE);
        emptyView.setText(LocaleController.getString(R.string.TigiFeedEmpty));
    }

    /* posts from messages */

    protected ArrayList<FeedPost> buildPosts(TLRPC.Chat chat, ArrayList<TLRPC.Message> messages) {
        return buildPosts(chat, messages, new HashMap<>());
    }

    /**
     * albums maps grouped_id to posts already shown; photos of an album that continues from the previous page are
     * appended to that post instead of making a second card (the post object is then not in the returned list).
     */
    protected ArrayList<FeedPost> buildPosts(TLRPC.Chat chat, ArrayList<TLRPC.Message> messages, HashMap<Long, FeedPost> albums) {
        final ArrayList<FeedPost> out = new ArrayList<>();
        if (chat == null || messages == null) {
            return out;
        }
        // history comes newest first, albums are shown oldest photo first
        for (int i = messages.size() - 1; i >= 0; i--) {
            final TLRPC.Message message = messages.get(i);
            if (message == null || message instanceof TLRPC.TL_messageEmpty || message instanceof TLRPC.TL_messageService) {
                continue;
            }
            final MessageObject object = new MessageObject(currentAccount, message, true, false);
            final long groupId = message.grouped_id;
            FeedPost post = groupId != 0 ? albums.get(groupId) : null;
            if (post != null && !out.contains(post)) {
                // the rest of an album from an earlier page: those messages are older, they go first
                post.messages.add(0, object);
                if (isCardMedia(object)) {
                    post.media.add(0, object);
                }
                if (TextUtils.isEmpty(post.text) && !TextUtils.isEmpty(object.caption)) {
                    post.text = object.caption;
                }
                continue;
            }
            if (post == null) {
                post = new FeedPost();
                post.chat = chat;
                post.date = message.date;
                post.groupId = groupId;
                if (!chat.broadcast && message.from_id instanceof TLRPC.TL_peerUser) {
                    post.author = getMessagesController().getUser(message.from_id.user_id);
                }
                out.add(post);
                if (groupId != 0) {
                    albums.put(groupId, post);
                }
            }
            post.messages.add(object);
            if (isCardMedia(object)) {
                post.media.add(object);
            }
            if (TigiArticle.isArticle(object)) {
                // an article's card shows its title and lead itself; the caption is not repeated above it
            } else if (post.text == null || post.text.length() == 0) {
                post.text = !TextUtils.isEmpty(object.caption) ? object.caption : (post.media.isEmpty() && !TextUtils.isEmpty(object.messageText) && describeUnsupported(object) == null && !TigiAttachmentView.isBigEmoji(object) ? object.messageText : null);
            }
            if (post.media.isEmpty() && post.fallback == null) {
                post.fallback = describeUnsupported(object);
            }
        }
        final ArrayList<FeedPost> valid = new ArrayList<>();
        for (int i = 0; i < out.size(); i++) {
            if (out.get(i).isValid() && !isLowValue(out.get(i))) {
                valid.add(out.get(i));
            }
        }
        Collections.sort(valid, (a, b) -> b.date - a.date);
        return valid;
    }

    /**
     * Posts that only make sense in the chat: text made only of punctuation (".", "...", "-") and short replies to
     * another post, which read as fragments without it. Only text-only posts are judged; anything with media, a poll,
     * audio, a file or a link stays. The messages themselves are untouched and still show in the chat.
     */
    protected static boolean isLowValue(FeedPost post) {
        if (post == null || post.sponsored || post.messages.isEmpty() || !post.media.isEmpty()) {
            return false;
        }
        for (int i = 0; i < post.messages.size(); i++) {
            if (TigiAttachmentView.kindOf(post.messages.get(i)) != TigiAttachmentView.KIND_NONE) {
                return false;
            }
        }
        if (!TextUtils.isEmpty(post.fallback)) {
            return false;
        }
        final String text = post.text != null ? post.text.toString().trim() : "";
        boolean meaningful = false;
        for (int i = 0; i < text.length() && !meaningful; ) {
            final int cp = text.codePointAt(i);
            final int type = Character.getType(cp);
            // letters, digits and emoji carry meaning; punctuation and separators alone do not
            meaningful = Character.isLetterOrDigit(cp) || type == Character.OTHER_SYMBOL || type == Character.SURROGATE;
            i += Character.charCount(cp);
        }
        if (!meaningful) {
            return true;
        }
        final TLRPC.Message first = post.primary().messageOwner;
        return first.reply_to != null && first.reply_to.reply_to_msg_id != 0 && text.length() < 25;
    }

    /* hearts and reactions */

    protected String heartEmoji() {
        final String heart = TigiHeart.find(getMediaDataController().getReactionsList());
        return heart != null ? heart : TigiHeart.HEART;
    }

    protected static boolean isHeart(TLRPC.Reaction reaction) {
        return TigiHeart.isHeart(reaction);
    }

    /** Whether the channel allows this reaction at all. Unknown (no full info yet) counts as allowed. */
    protected boolean isReactionAllowed(FeedPost post, ReactionsLayoutInBubble.VisibleReaction reaction) {
        // a reaction already on the post can always be added, whatever the list says
        if (reaction == null || countOf(post.primary(), reaction) > 0) {
            return true;
        }
        final TLRPC.ChatFull full = getMessagesController().getChatFull(post.chat.id);
        if (full == null || full.available_reactions == null) {
            return true;
        }
        if (full.available_reactions instanceof TLRPC.TL_chatReactionsNone) {
            return false;
        }
        if (full.available_reactions instanceof TLRPC.TL_chatReactionsSome) {
            final ArrayList<TLRPC.Reaction> list = ((TLRPC.TL_chatReactionsSome) full.available_reactions).reactions;
            for (int i = 0; i < list.size(); i++) {
                if (sameReaction(ReactionsLayoutInBubble.VisibleReaction.fromTL(list.get(i)), reaction)) {
                    return true;
                }
            }
            return false;
        }
        if (full.available_reactions instanceof TLRPC.TL_chatReactionsAll) {
            return reaction.emojicon != null || ((TLRPC.TL_chatReactionsAll) full.available_reactions).allow_custom;
        }
        return true;
    }

    /**
     * The reaction Like sends: the heart when the channel allows it; otherwise the post's most used reaction, else
     * the channel's first allowed one, so Like works in channels that chose their own reactions. Null when the
     * channel has reactions turned off.
     */
    protected ReactionsLayoutInBubble.VisibleReaction likeReaction(FeedPost post) {
        final ReactionsLayoutInBubble.VisibleReaction heart = ReactionsLayoutInBubble.VisibleReaction.fromEmojicon(heartEmoji());
        if (isReactionAllowed(post, heart)) {
            return heart;
        }
        final TLRPC.TL_messageReactions reactions = post.primary().messageOwner.reactions;
        TLRPC.ReactionCount top = null;
        if (reactions != null) {
            for (int i = 0; i < reactions.results.size(); i++) {
                final TLRPC.ReactionCount count = reactions.results.get(i);
                final boolean usable = count.reaction instanceof TLRPC.TL_reactionEmoji || count.reaction instanceof TLRPC.TL_reactionCustomEmoji;
                if (usable && (top == null || count.count > top.count)) {
                    top = count;
                }
            }
        }
        if (top != null) {
            return ReactionsLayoutInBubble.VisibleReaction.fromTL(top.reaction);
        }
        final TLRPC.ChatFull full = getMessagesController().getChatFull(post.chat.id);
        if (full != null && full.available_reactions instanceof TLRPC.TL_chatReactionsSome) {
            final ArrayList<TLRPC.Reaction> list = ((TLRPC.TL_chatReactionsSome) full.available_reactions).reactions;
            return list.isEmpty() ? null : ReactionsLayoutInBubble.VisibleReaction.fromTL(list.get(0));
        }
        return full != null && full.available_reactions instanceof TLRPC.TL_chatReactionsNone ? null : heart;
    }

    /** Whether the person reacted to the post with its Like reaction. */
    protected boolean likeChosen(FeedPost post) {
        final ReactionsLayoutInBubble.VisibleReaction like = likeReaction(post);
        if (like == null) {
            return false;
        }
        final ArrayList<ReactionsLayoutInBubble.VisibleReaction> chosen = post.primary().getChoosenReactions();
        for (int i = 0; i < chosen.size(); i++) {
            if (sameReaction(chosen.get(i), like)) {
                return true;
            }
        }
        return false;
    }

    protected static int countOf(MessageObject message, ReactionsLayoutInBubble.VisibleReaction reaction) {
        if (message == null || reaction == null || message.messageOwner.reactions == null) {
            return 0;
        }
        for (int i = 0; i < message.messageOwner.reactions.results.size(); i++) {
            final TLRPC.ReactionCount count = message.messageOwner.reactions.results.get(i);
            if (sameReaction(ReactionsLayoutInBubble.VisibleReaction.fromTL(count.reaction), reaction)) {
                return count.count;
            }
        }
        return 0;
    }

    /** The same reaction, also when one heart is written with the emoji variation selector and the other without. */
    protected static boolean sameReaction(ReactionsLayoutInBubble.VisibleReaction a, ReactionsLayoutInBubble.VisibleReaction b) {
        if (a == null || b == null) {
            return false;
        }
        if (a.documentId != 0 || b.documentId != 0) {
            return a.documentId == b.documentId;
        }
        return a.emojicon != null && b.emojicon != null
            && a.emojicon.replace("\uFE0F", "").equals(b.emojicon.replace("\uFE0F", ""));
    }

    protected static int heartCount(MessageObject message) {
        if (message.messageOwner.reactions == null) {
            return 0;
        }
        for (int i = 0; i < message.messageOwner.reactions.results.size(); i++) {
            final TLRPC.ReactionCount count = message.messageOwner.reactions.results.get(i);
            if (isHeart(count.reaction)) {
                return count.count;
            }
        }
        return 0;
    }

    protected static boolean heartChosen(MessageObject message) {
        if (message.messageOwner.reactions == null) {
            return false;
        }
        for (int i = 0; i < message.messageOwner.reactions.results.size(); i++) {
            final TLRPC.ReactionCount count = message.messageOwner.reactions.results.get(i);
            if (isHeart(count.reaction) && count.chosen) {
                return true;
            }
        }
        return false;
    }

    /** Returns false when the reaction could not be sent at all (not allowed in this channel). */
    protected boolean applyReaction(FeedPost post, ReactionsLayoutInBubble.VisibleReaction reaction, boolean big, boolean addToRecent) {
        return applyReaction(post, reaction, big, addToRecent, false);
    }

    /**
     * Sends the reaction; with `animate`, a reaction that is added plays Telegram's own reaction animation where it
     * shows under the card.
     */
    protected boolean applyReaction(FeedPost post, ReactionsLayoutInBubble.VisibleReaction reaction, boolean big, boolean addToRecent, boolean animate) {
        if (post == null || post.messages.isEmpty() || reaction == null) {
            return false;
        }
        if (!isReactionAllowed(post, reaction)) {
            BulletinFactory.of(this).createSimpleBulletin(R.raw.error, LocaleController.getString(R.string.TigiReactionNotAllowed)).show();
            return false;
        }
        final MessageObject message = post.primary();
        final boolean added = message.selectReaction(reaction, big, false);
        final ArrayList<ReactionsLayoutInBubble.VisibleReaction> chosen = new ArrayList<>(message.getChoosenReactions());
        getSendMessagesHelper().sendReaction(message, chosen, added ? reaction : null, big, addToRecent, this, null, error -> {
            // the server said no (limit, reactions turned off meanwhile, flood): undo the local change
            message.selectReaction(reaction, big, false);
            refreshPost(post);
            if (!isDead()) {
                BulletinFactory.of(this).createSimpleBulletin(R.raw.error, LocaleController.getString(R.string.TigiReactionFailed)).show();
            }
        });
        refreshPost(post);
        if (added && animate) {
            playReactionEffect(post, reaction);
        }
        return true;
    }

    protected boolean toggleHeart(FeedPost post) {
        return toggleHeart(post, false);
    }

    protected boolean toggleHeart(FeedPost post, boolean animate) {
        final ReactionsLayoutInBubble.VisibleReaction like = likeReaction(post);
        if (like == null) {
            BulletinFactory.of(this).createSimpleBulletin(R.raw.error, LocaleController.getString(R.string.TigiReactionsOff)).show();
            return false;
        }
        return applyReaction(post, like, false, false, animate);
    }

    /**
     * Telegram's reaction animation as in a chat (the emoji plays with its small effect around it), on the place the
     * reaction shows under the card: the Like button or the reaction's chip. Telegram's overlay plays on a view's
     * corner, so a small anchor follows the reaction's centre while it plays.
     */
    protected void playReactionEffect(FeedPost post, ReactionsLayoutInBubble.VisibleReaction reaction) {
        final View card = findPostView(post);
        if (!(card instanceof FeedCell) || overlay == null || !(overlay.getParent() instanceof ViewGroup)) {
            return;
        }
        final FeedCell cell = (FeedCell) card;
        final ViewGroup root = (ViewGroup) overlay.getParent();
        if (reactionAnchor == null || reactionAnchor.getParent() != root) {
            reactionAnchor = new View(root.getContext());
            reactionAnchor.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            root.addView(reactionAnchor, LayoutHelper.createFrame(REACTION_ANCHOR_SIZE, REACTION_ANCHOR_SIZE, Gravity.TOP | Gravity.LEFT));
        }
        stopFollowingReaction();
        final int[] center = new int[2];
        final int[] rootLocation = new int[2];
        anchorFollower = () -> {
            if (cell.post == post && cell.reactionCenter(reaction, center)) {
                root.getLocationInWindow(rootLocation);
                reactionAnchor.setTranslationX(center[0] - rootLocation[0] - dp(REACTION_ANCHOR_SIZE) / 2f);
                reactionAnchor.setTranslationY(center[1] - rootLocation[1] - dp(REACTION_ANCHOR_SIZE) / 2f);
            }
            return true;
        };
        root.getViewTreeObserver().addOnPreDrawListener(anchorFollower);
        anchorFollower.onPreDraw();
        ReactionsEffectOverlay.removeCurrent(false);
        ReactionsEffectOverlay.show(this, null, reactionAnchor, null, 0, 0, reaction, currentAccount, ReactionsEffectOverlay.SHORT_ANIMATION);
        ReactionsEffectOverlay.startAnimation();
        AndroidUtilities.runOnUIThread(stopFollowingTask, REACTION_EFFECT_MS);
    }

    private final Runnable stopFollowingTask = this::stopFollowingReaction;

    private void stopFollowingReaction() {
        AndroidUtilities.cancelRunOnUIThread(stopFollowingTask);
        if (anchorFollower != null && reactionAnchor != null && reactionAnchor.getParent() != null) {
            ((View) reactionAnchor.getParent()).getViewTreeObserver().removeOnPreDrawListener(anchorFollower);
        }
        anchorFollower = null;
    }

    protected void refreshPost(FeedPost post) {
        onPostRefreshed(post);
        if (listView == null) {
            return;
        }
        for (int i = 0; i < listView.getChildCount(); i++) {
            final View child = listView.getChildAt(i);
            if (child instanceof FeedCell && ((FeedCell) child).post == post) {
                ((FeedCell) child).bindActions();
            }
        }
    }

    /* video */

    /** Autoplay follows Telegram's own settings: autoplay videos/GIFs and the auto-download rules for this network. */
    private static final int PREFETCH_POSTS = 40;

    /**
     * On Wi-Fi (and when the user allows it), downloads the photos of the first posts in the background, so the feed
     * opens instantly and reads without mobile data later. Video thumbnails only; videos stream when played.
     */
    protected void prefetchOnWifi(ArrayList<FeedPost> list) {
        if (list == null || !TigiDataSaverActivity.prefetchAllowed()) {
            return;
        }
        final FileLoader loader = FileLoader.getInstance(currentAccount);
        for (int i = 0; i < list.size() && i < PREFETCH_POSTS; i++) {
            final FeedPost post = list.get(i);
            for (int m = 0; m < post.media.size(); m++) {
                final MessageObject object = post.media.get(m);
                if (object.photoThumbs == null || object.photoThumbs.isEmpty()) {
                    continue;
                }
                final TLRPC.PhotoSize size = FileLoader.getClosestPhotoSizeWithSize(object.photoThumbs, AndroidUtilities.getPhotoSize());
                final ImageLocation location = ImageLocation.getForObject(size, object.photoThumbsObject);
                if (location != null) {
                    loader.loadFile(location, object, "jpg", FileLoader.PRIORITY_LOW, 1);
                }
            }
        }
    }

    protected boolean canAutoplay(MessageObject message) {
        if (message == null || message.isRoundVideo() || !TigiDataSaverActivity.autoplayAllowed()) {
            return false;
        }
        if (message.isGif()) {
            return SharedConfig.isAutoplayGifs() && DownloadController.getInstance(currentAccount).canDownloadMedia(message);
        }
        if (message.isVideo()) {
            return SharedConfig.isAutoplayVideo() && DownloadController.getInstance(currentAccount).canDownloadMedia(message);
        }
        return false;
    }

    private float visibleFraction(View cell, View part) {
        if (listView == null || cell == null || part == null || part.getHeight() <= 0 || part.getVisibility() != View.VISIBLE) {
            return 0;
        }
        final int top = cell.getTop() + part.getTop();
        final int bottom = top + part.getHeight();
        final int visibleTop = Math.max(top, listView.getPaddingTop());
        final int visibleBottom = Math.min(bottom, listView.getHeight() - listView.getPaddingBottom());
        return Math.max(0, visibleBottom - visibleTop) / (float) part.getHeight();
    }

    /** Plays the video of the most visible card (if autoplay is allowed) and stops any other. */
    protected void checkAutoplay() {
        if (listView == null || inlinePlayer == null || paused || isDead()) {
            return;
        }
        FeedCell best = null;
        float bestFraction = 0;
        for (int i = 0; i < listView.getChildCount(); i++) {
            final View child = listView.getChildAt(i);
            if (child instanceof FeedCell) {
                final float fraction = visibleFraction(child, ((FeedCell) child).mediaFrame);
                if (fraction > bestFraction) {
                    bestFraction = fraction;
                    best = (FeedCell) child;
                }
            }
        }
        final FeedCell.PhotoPage page = best != null && bestFraction >= 0.6f ? best.visiblePage() : null;
        final MessageObject message = page != null ? page.message : null;
        if (message != null && inlinePlayer.isPlaying(message)) {
            return;
        }
        if (message != null && canAutoplay(message)) {
            page.startPlayback();
        } else if (inlinePlayer.getMessage() != null && (best == null || !best.hosts(inlinePlayer.getMessage()))) {
            inlinePlayer.stop();
        }
    }

    private void stopIfScrolledAway() {
        if (listView == null || inlinePlayer == null || inlinePlayer.getMessage() == null) {
            return;
        }
        for (int i = 0; i < listView.getChildCount(); i++) {
            final View child = listView.getChildAt(i);
            if (child instanceof FeedCell && ((FeedCell) child).hosts(inlinePlayer.getMessage())) {
                if (visibleFraction(child, ((FeedCell) child).mediaFrame) < 0.3f) {
                    inlinePlayer.stop();
                }
                return;
            }
        }
        // its card was recycled
        inlinePlayer.stop();
    }

    /* sponsored messages (Telegram's API terms: channel ads must be shown and their views/clicks reported) */

    private final java.util.HashSet<String> viewedSponsored = new java.util.HashSet<>();

    protected FeedPost makeSponsoredPost(TLRPC.Chat chat, MessageObject message) {
        final FeedPost post = new FeedPost();
        post.chat = chat;
        post.sponsored = true;
        post.date = message.messageOwner.date;
        post.messages.add(message);
        post.text = message.messageText;
        return post;
    }

    private void logSponsoredView(MessageObject message) {
        if (message == null || message.sponsoredId == null) {
            return;
        }
        final String key = org.telegram.messenger.Utilities.bytesToHex(message.sponsoredId);
        if (!viewedSponsored.add(key)) {
            return;
        }
        final TLRPC.TL_messages_viewSponsoredMessage req = new TLRPC.TL_messages_viewSponsoredMessage();
        req.random_id = message.sponsoredId;
        getConnectionsManager().sendRequest(req, null);
    }

    private void openSponsored(MessageObject message) {
        if (message == null || getParentActivity() == null) {
            return;
        }
        final TLRPC.TL_messages_clickSponsoredMessage req = new TLRPC.TL_messages_clickSponsoredMessage();
        req.random_id = message.sponsoredId;
        getConnectionsManager().sendRequest(req, null);
        if (!TextUtils.isEmpty(message.sponsoredUrl)) {
            Browser.openUrl(getParentActivity(), message.sponsoredUrl);
        }
    }

    private void showSponsoredInfo(MessageObject message) {
        if (message == null || getParentActivity() == null) {
            return;
        }
        final StringBuilder text = new StringBuilder(LocaleController.getString(R.string.TigiSponsoredInfo));
        if (!TextUtils.isEmpty(message.sponsoredInfo)) {
            text.append("\n\n").append(message.sponsoredInfo);
        }
        if (!TextUtils.isEmpty(message.sponsoredAdditionalInfo)) {
            text.append("\n").append(message.sponsoredAdditionalInfo);
        }
        new org.telegram.ui.ActionBar.AlertDialog.Builder(getParentActivity(), getResourceProvider())
            .setTitle(LocaleController.getString(R.string.SponsoredMessage2))
            .setMessage(text.toString())
            .setPositiveButton(LocaleController.getString(R.string.OK), null)
            .show();
    }

    /* comments and links */

    /** The post's comment thread in the linked discussion group; without one, the post in the channel chat. */
    protected void openComments(FeedPost post) {
        if (post == null || post.messages.isEmpty() || post.chat == null || isDead()) {
            return;
        }
        final MessageObject message = post.primary();
        if (BuildVars.TIGI_COMMENTS && getParentActivity() != null && message.getId() > 0) {
            final TLRPC.MessageReplies postReplies = message.messageOwner.replies;
            final boolean commentsOn = postReplies != null && postReplies.comments;
            if (!commentsOn) {
                if (ChatObject.canChangeChatInfo(post.chat)) {
                    // the owner gets the sheet that turns comments on
                    showDialog(new TigiCommentsSheet(this, post.chat, message));
                } else {
                    BulletinFactory.of(this).createSimpleBulletin(R.raw.chats_infotip, LocaleController.getString(R.string.NilakCommentsOff)).show();
                }
                return;
            }
            // comments open in Telegram's own comment thread: the full keyboard with emoji, animated emoji,
            // stickers, GIFs, voice, replies and reactions, in the Nilak colours
        }
        final TLRPC.MessageReplies replies = message.messageOwner.replies;
        if (replies == null || !replies.comments || message.getId() <= 0) {
            openPostInChat(post, message);
            return;
        }
        final TLRPC.Chat chat = post.chat;
        final TLRPC.TL_messages_getDiscussionMessage req = new TLRPC.TL_messages_getDiscussionMessage();
        req.peer = getMessagesController().getInputPeer(-chat.id);
        req.msg_id = message.getId();
        final int requestId = getConnectionsManager().sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (isDead()) {
                return;
            }
            if (response instanceof TLRPC.TL_messages_discussionMessage) {
                final TLRPC.TL_messages_discussionMessage res = (TLRPC.TL_messages_discussionMessage) response;
                getMessagesController().putUsers(res.users, false);
                getMessagesController().putChats(res.chats, false);
                final ArrayList<MessageObject> thread = new ArrayList<>();
                for (int i = 0; i < res.messages.size(); i++) {
                    thread.add(new MessageObject(currentAccount, res.messages.get(i), true, true));
                }
                if (!thread.isEmpty()) {
                    // the same way Telegram opens a comments link
                    final Bundle args = new Bundle();
                    args.putLong("chat_id", -thread.get(0).getDialogId());
                    args.putInt("message_id", Math.max(1, message.getId()));
                    final ChatActivity chatActivity = new ChatActivity(args);
                    chatActivity.setThreadMessages(thread, chat, req.msg_id, res.read_inbox_max_id, res.read_outbox_max_id, null);
                    presentFragment(chatActivity);
                    return;
                }
            }
            openPostInChat(post, message);
        }));
        getConnectionsManager().bindRequestToGuid(requestId, classGuid);
    }

    /** Taps on links, @mentions and #hashtags in captions go where they go in a chat. */
    protected void onCaptionLinkClicked(ClickableSpan span) {
        if (getParentActivity() == null) {
            return;
        }
        if (span instanceof URLSpanUserMention) {
            final long userId = org.telegram.messenger.Utilities.parseLong(((URLSpanUserMention) span).getURL());
            if (userId != 0) {
                TigiNavigation.openProfile(this, userId);
            }
        } else if (span instanceof URLSpan) {
            final String url = ((URLSpan) span).getURL();
            if (url == null) {
                return;
            }
            if (url.startsWith("@")) {
                getMessagesController().openByUserName(url.substring(1), this, 1);
            } else if (url.startsWith("#") && url.length() > 1 && BuildVars.TIGI_EXPLORE) {
                // a hashtag opens Explore on that tag
                final Bundle args = new Bundle();
                args.putString("hashtag", url.substring(1).replaceAll("@.*$", ""));
                presentFragment(new ExploreActivity(args));
            } else if (url.startsWith("#") || url.startsWith("$")) {
                presentFragment(new org.telegram.ui.Components.HashtagActivity(url, getResourceProvider()));
            } else if (url.startsWith("/")) {
                // bot commands mean nothing outside the chat
            } else {
                Browser.openUrl(getParentActivity(), url);
            }
        } else {
            span.onClick(fragmentView);
        }
    }

    private final LinkMovementMethod captionLinks = new LinkMovementMethod() {
        @Override
        public boolean onTouchEvent(TextView widget, Spannable buffer, MotionEvent event) {
            final int action = event.getAction();
            if (action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_DOWN) {
                return false;
            }
            final Layout layout = widget.getLayout();
            if (layout == null) {
                return false;
            }
            final int x = (int) event.getX() - widget.getTotalPaddingLeft() + widget.getScrollX();
            final int y = (int) event.getY() - widget.getTotalPaddingTop() + widget.getScrollY();
            final int line = layout.getLineForVertical(y);
            if (x < layout.getLineLeft(line) || x > layout.getLineRight(line)) {
                return false;
            }
            final int offset = layout.getOffsetForHorizontal(line, x);
            final ClickableSpan[] spans = buffer.getSpans(offset, offset, ClickableSpan.class);
            if (spans.length == 0) {
                return false;
            }
            if (action == MotionEvent.ACTION_UP) {
                onCaptionLinkClicked(spans[0]);
            }
            return true;
        }
    };

    /**
     * Photos and videos the card's pager shows. Videos and GIFs count even without a thumbnail (long films are often
     * sent without one) and round videos stay out; photos need their sizes to be drawn at all.
     */
    protected static boolean isCardMedia(MessageObject message) {
        if (message == null || message.messageOwner == null) {
            return false;
        }
        if (message.isPhoto()) {
            return message.photoThumbs != null && !message.photoThumbs.isEmpty();
        }
        return (message.isVideo() || message.isGif()) && !message.isRoundVideo() && message.getDocument() != null;
    }

    /** Width / height of a photo or video, from its thumbnail or the video's own size; 1 when unknown. */
    private static final float MAX_MEDIA_SCREEN_SHARE = 0.6f;
    private static final int BUTTON_HEIGHT = 34;
    private static final int AD_BUTTON_HEIGHT = 36;
    private static final int BUTTON_LINK_ICON = 16;

    protected static float mediaRatio(MessageObject message) {
        final TLRPC.PhotoSize size = FileLoader.getClosestPhotoSizeWithSize(message.photoThumbs, AndroidUtilities.getPhotoSize());
        if (size != null && size.w > 0 && size.h > 0) {
            return size.w / (float) size.h;
        }
        final TLRPC.Document document = message.getDocument();
        if (document != null) {
            for (int i = 0; i < document.attributes.size(); i++) {
                final TLRPC.DocumentAttribute attribute = document.attributes.get(i);
                if ((attribute instanceof TLRPC.TL_documentAttributeVideo || attribute instanceof TLRPC.TL_documentAttributeImageSize) && attribute.w > 0 && attribute.h > 0) {
                    return attribute.w / (float) attribute.h;
                }
            }
        }
        return message.isVideo() ? 16f / 9f : 1f;
    }

    /** Volume up while a video plays muted turns the sound on (Instagram, TikTok); the key still changes the volume. */
    public void onVolumeUp() {
        if (inlinePlayer == null || !inlinePlayer.isActive() || !inlinePlayer.isMuted()) {
            return;
        }
        inlinePlayer.setMuted(false);
        onSoundChanged();
    }

    /** The sound changed outside a tap on the video (volume key, another screen): redraw the visible controls. */
    protected void onSoundChanged() {
        refreshSoundControls(listView);
    }

    private void refreshSoundControls(View view) {
        if (view instanceof FeedCell.PhotoPage) {
            ((FeedCell.PhotoPage) view).updateControls();
            if (inlinePlayer != null && inlinePlayer.isPlaying(((FeedCell.PhotoPage) view).message)) {
                ((FeedCell.PhotoPage) view).flashSound();
            }
        } else if (view instanceof ViewGroup) {
            final ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                refreshSoundControls(group.getChildAt(i));
            }
        }
    }

    /** A label for posts the cards can't show; null when the post is shown normally. */
    protected CharSequence describeUnsupported(MessageObject message) {
        if (message == null || message.messageOwner == null) {
            return null;
        }
        final TLRPC.MessageMedia media = MessageObject.getMedia(message.messageOwner);
        if (media == null || media instanceof TLRPC.TL_messageMediaEmpty || media instanceof TLRPC.TL_messageMediaWebPage) {
            return null;
        }
        if (message.isRoundVideo()) {
            return LocaleController.getString(R.string.AttachRound);
        }
        if (message.isVoice()) {
            return LocaleController.getString(R.string.AttachAudio);
        }
        if (message.isMusic()) {
            return LocaleController.getString(R.string.AttachMusic);
        }
        if (message.isSticker() || message.isAnimatedSticker()) {
            return LocaleController.getString(R.string.AttachSticker);
        }
        if (media instanceof TLRPC.TL_messageMediaPoll) {
            final TLRPC.TL_messageMediaPoll poll = (TLRPC.TL_messageMediaPoll) media;
            final String question = poll.poll != null && poll.poll.question != null ? poll.poll.question.text : null;
            return TextUtils.isEmpty(question) ? LocaleController.getString(R.string.Poll) : LocaleController.getString(R.string.Poll) + ": " + question;
        }
        if (media instanceof TLRPC.TL_messageMediaGeo || media instanceof TLRPC.TL_messageMediaGeoLive || media instanceof TLRPC.TL_messageMediaVenue) {
            return LocaleController.getString(R.string.AttachLocation);
        }
        if (media instanceof TLRPC.TL_messageMediaContact) {
            return LocaleController.getString(R.string.AttachContact);
        }
        if (media instanceof TLRPC.TL_messageMediaGame) {
            return LocaleController.getString(R.string.AttachGame);
        }
        if (message.getDocument() != null && !message.isVideo() && !message.isGif()) {
            final String name = FileLoader.getDocumentFileName(message.getDocument());
            return TextUtils.isEmpty(name) ? LocaleController.getString(R.string.AttachDocument) : LocaleController.getString(R.string.AttachDocument) + ": " + name;
        }
        if (message.isPhoto() || message.isVideo() || message.isGif()) {
            return null;
        }
        return LocaleController.getString(R.string.TigiPostUnsupported);
    }

    /** A post's reactions or state changed; screens with their own cells redraw them here. */
    protected void onPostRefreshed(FeedPost post) {
    }

    /** Shows Telegram's reaction bar right above the point (screen coordinates) that was pressed. */
    protected void showReactionPicker(FeedPost post, float pressRawX, float pressRawY) {
        showReactionPicker(post, pressRawX, pressRawY, null);
    }

    /**
     * Telegram's reaction bar. With an anchor (the card's like row) it sits right above that row, where the chosen
     * reaction shows up afterwards; without one it opens just above the finger.
     */
    protected void showReactionPicker(FeedPost post, float pressRawX, float pressRawY, View anchor) {
        if (overlay == null || isDead() || post == null || post.messages.isEmpty()) {
            return;
        }
        hideReactionPicker();
        final Context context = fragmentView.getContext();
        final MessageObject message = post.primary();
        final TLRPC.ChatFull full = getMessagesController().getChatFull(post.chat.id);
        if (full == null && pendingPickerPost != post) {
            // The bar lists only the reactions this channel allows, so it opens once Telegram has sent them
            pendingPickerPost = post;
            pendingPickerX = pressRawX;
            pendingPickerY = pressRawY;
            pendingPickerAnchor = anchor;
            getMessagesController().loadFullChat(post.chat.id, 0, true);
            AndroidUtilities.runOnUIThread(showPendingPickerTask, PICKER_INFO_WAIT_MS);
            return;
        }
        pendingPickerPost = null;
        AndroidUtilities.cancelRunOnUIThread(showPendingPickerTask);

        pickerScrim = new View(context);
        pickerScrim.setBackgroundColor(0x33000000);
        pickerScrim.setOnClickListener(v -> hideReactionPicker());
        overlay.addView(pickerScrim, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        pickerLayout = new ReactionsContainerLayout(ReactionsContainerLayout.TYPE_DEFAULT, this, context, currentAccount, getResourceProvider());
        pickerLayout.setClipChildren(false);
        pickerLayout.setClipToPadding(false);
        pickerLayout.setFlippedVertically(true);
        pickerLayout.setPadding(dp(4), dp(22), dp(4), dp(4));
        pickerLayout.setDelegate(new ReactionsContainerLayout.ReactionsContainerDelegate() {
            @Override
            public void onReactionClicked(View view, ReactionsLayoutInBubble.VisibleReaction visibleReaction, boolean longpress, boolean addToRecent) {
                applyReaction(post, visibleReaction, longpress, addToRecent, true);
                AndroidUtilities.runOnUIThread(() -> hideReactionPicker());
            }

            @Override
            public void hideMenu() {
                hideReactionPicker();
            }
        });

        // the overlay is GONE until now (height 0), so measure against the screen itself
        final int[] rootLocation = new int[2];
        fragmentView.getLocationOnScreen(rootLocation);
        final int containerHeight = fragmentView.getHeight();
        final int pickerHeight = dp(70 + 22);
        int top;
        if (anchor != null && anchor.isAttachedToWindow() && anchor.getHeight() > 0) {
            final int[] anchorLocation = new int[2];
            anchor.getLocationOnScreen(anchorLocation);
            top = anchorLocation[1] - rootLocation[1] - pickerHeight + dp(14);
        } else {
            top = (int) (pressRawY - rootLocation[1]) - pickerHeight - dp(8);
        }
        final int minTop = Math.max(AndroidUtilities.statusBarHeight, dp(24)) + dp(8);
        final int bottomSpace = hasMainTabs ? TigiNavigation.tabsBottomSpace() : dp(8);
        final int maxTop = Math.max(minTop, containerHeight - pickerHeight - bottomSpace);
        top = Math.max(minTop, Math.min(maxTop, top));
        final FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, pickerHeight);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.leftMargin = dp(8);
        params.topMargin = top;
        overlay.addView(pickerLayout, params);
        overlay.setVisibility(View.VISIBLE);
        pickerLayout.setMessage(message, full, true);
    }

    /** Opens the reaction bar that waited for the channel's allowed reactions (or for the wait to end) */
    private void showPendingPicker() {
        final FeedPost post = pendingPickerPost;
        if (post == null) {
            return;
        }
        final View anchor = pendingPickerAnchor;
        pendingPickerAnchor = null;
        if (anchor != null && !anchor.isAttachedToWindow()) {
            // The card scrolled away meanwhile
            pendingPickerPost = null;
            AndroidUtilities.cancelRunOnUIThread(showPendingPickerTask);
            return;
        }
        showReactionPicker(post, pendingPickerX, pendingPickerY, anchor);
    }

    private final Runnable showPendingPickerTask = this::showPendingPicker;

    /** The card showing this post, if it is on screen. */
    protected View findPostView(FeedPost post) {
        if (listView == null) {
            return null;
        }
        for (int i = 0; i < listView.getChildCount(); i++) {
            final View child = listView.getChildAt(i);
            if (child instanceof FeedCell && ((FeedCell) child).post == post) {
                return child;
            }
        }
        return null;
    }

    protected void hideReactionPicker() {
        if (overlay == null) {
            return;
        }
        if (pickerLayout != null) {
            overlay.removeView(pickerLayout);
            pickerLayout = null;
        }
        if (pickerScrim != null) {
            overlay.removeView(pickerScrim);
            pickerScrim = null;
        }
        overlay.setVisibility(View.GONE);
    }

    /* navigation */

    protected void openChannelFeed(TLRPC.Chat chat) {
        if (chat == null) {
            return;
        }
        final Bundle args = new Bundle();
        args.putLong("chat_id", chat.id);
        presentFragment(new ChannelFeedActivity(args));
    }

    protected void openMediaViewer(FeedPost post, int index) {
        if (getParentActivity() == null || post == null || post.media.isEmpty()) {
            return;
        }
        if (inlinePlayer != null) {
            inlinePlayer.stop();
        }
        PhotoViewer.getInstance().setParentActivity(this);
        PhotoViewer.getInstance().openPhoto(new ArrayList<>(post.media), Math.max(0, Math.min(index, post.media.size() - 1)), -post.chat.id, 0, 0, new PhotoViewer.EmptyPhotoViewerProvider());
    }

    protected void openPostInChat(FeedPost post, MessageObject message) {
        if (post == null || post.chat == null || message == null) {
            return;
        }
        final Bundle args = new Bundle();
        args.putLong("chat_id", post.chat.id);
        args.putInt("message_id", message.getId());
        presentFragment(new ChatActivity(args));
    }

    /** The card's three-dot menu: everything Telegram allows for this post, plus report for other people's posts. */
    /** Home and Reels skip hidden channels and "Not interested" posts; a channel's own feed shows everything. */
    protected boolean appliesFeedFilter() {
        return false;
    }

    /**
     * The ⋮ sheet of a post: Save, Share and Send as big shortcuts, then the controls. Other people's posts get
     * Not interested, Hide, Copy link, View in chat, Unfollow and Report (last, red); posts the user can manage get
     * Edit, Pin, Statistics, Copy link, View in chat and Delete.
     */
    protected void showPostMenu(FeedPost post, View anchor) {
        if (post == null || post.messages.isEmpty() || post.chat == null || isDead() || getParentActivity() == null) {
            return;
        }
        final MessageObject primary = post.primary();
        // the caption lives on one message of an album; that is the one to edit
        MessageObject captionMessage = primary;
        for (int i = 0; i < post.messages.size(); i++) {
            if (!TextUtils.isEmpty(post.messages.get(i).caption)) {
                captionMessage = post.messages.get(i);
                break;
            }
        }
        final MessageObject editTarget = captionMessage;
        final TLRPC.Chat chat = getMessagesController().getChat(post.chat.id) != null ? getMessagesController().getChat(post.chat.id) : post.chat;
        final boolean sent = primary.getId() > 0 && !primary.isSending() && !primary.isSendError();
        final TLRPC.ChatFull full = getMessagesController().getChatFull(chat.id);
        final boolean manages = ChatObject.canPost(chat) || primary.isOut();

        final Context context = getParentActivity();
        final org.telegram.ui.ActionBar.BottomSheet sheet = new org.telegram.ui.ActionBar.BottomSheet(context, false, getResourceProvider());
        final LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12), dp(4), dp(12), dp(8));

        if (sent) {
            final LinearLayout tiles = new LinearLayout(context);
            tiles.setOrientation(LinearLayout.HORIZONTAL);
            final boolean saved = TigiFeedPrefs.isSaved(currentAccount, chat.id, primary.getId());
            tiles.addView(sheetTile(context, R.drawable.tigi_save_24, LocaleController.getString(saved ? R.string.TigiUnsave : R.string.TigiSave), () -> {
                sheet.dismiss();
                final boolean nowSaved = TigiFeedPrefs.toggleSaved(currentAccount, chat.id, primary.getId());
                refreshPost(post);
                BulletinFactory.of(this).createSimpleBulletin(R.raw.msg_stories_saved, LocaleController.getString(nowSaved ? R.string.TigiSavedDone : R.string.TigiUnsavedDone)).show();
            }), LayoutHelper.createLinear(0, 76, 1f, 4, 4, 4, 8));
            tiles.addView(sheetTile(context, R.drawable.tigi_share_24, LocaleController.getString(R.string.ShareFile), () -> {
                sheet.dismiss();
                sharePost(post);
            }), LayoutHelper.createLinear(0, 76, 1f, 4, 4, 4, 8));
            tiles.addView(sheetTile(context, R.drawable.tigi_comment_24, LocaleController.getString(R.string.TigiSendToChat), () -> {
                sheet.dismiss();
                showDialog(org.telegram.ui.Components.ShareAlert.createShareAlert(context, primary, null, ChatObject.isChannelAndNotMegaGroup(chat), postLink(chat, primary), false));
            }), LayoutHelper.createLinear(0, 76, 1f, 4, 4, 4, 8));
            content.addView(tiles, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }

        if (!manages && sent && appliesFeedFilter()) {
            content.addView(sheetRow(context, R.drawable.msg_cancel, LocaleController.getString(R.string.TigiNotInterested), false, () -> {
                sheet.dismiss();
                TigiFeedPrefs.setNotInterested(currentAccount, chat.id, primary.getId(), true);
                removeFilteredPosts();
                BulletinFactory.of(this).createSimpleBulletin(R.raw.chats_hide, LocaleController.getString(R.string.TigiNotInterestedDone), LocaleController.getString(R.string.Undo), () -> {
                    TigiFeedPrefs.setNotInterested(currentAccount, chat.id, primary.getId(), false);
                    onFeedFilterUndone();
                }).show();
            }));
            content.addView(sheetRow(context, R.drawable.msg_block, LocaleController.formatString(R.string.TigiHideChannel, chat.title), false, () -> {
                sheet.dismiss();
                TigiFeedPrefs.setHidden(currentAccount, chat.id, true);
                removeFilteredPosts();
                BulletinFactory.of(this).createSimpleBulletin(R.raw.chats_hide, LocaleController.formatString(R.string.TigiHideChannelDone, chat.title), LocaleController.getString(R.string.Undo), () -> {
                    TigiFeedPrefs.setHidden(currentAccount, chat.id, false);
                    onFeedFilterUndone();
                }).show();
            }));
        }
        if (sent && editTarget.canEditMessage(chat)) {
            content.addView(sheetRow(context, R.drawable.msg_edit, LocaleController.getString(post.media.isEmpty() ? R.string.Edit : R.string.EditCaption), false, () -> {
                sheet.dismiss();
                final Bundle args = new Bundle();
                args.putLong("chat_id", chat.id);
                args.putInt("message_id", editTarget.getId());
                final ChatActivity chatActivity = new ChatActivity(args);
                chatActivity.setTigiEditMessage(editTarget);
                presentFragment(chatActivity);
            }));
        }
        if (sent && ChatObject.canPinMessages(chat)) {
            final boolean pinned = primary.messageOwner.pinned;
            content.addView(sheetRow(context, pinned ? R.drawable.msg_unpin : R.drawable.msg_pin, LocaleController.getString(pinned ? R.string.UnpinMessage : R.string.PinMessage), false, () -> {
                sheet.dismiss();
                getMessagesController().pinMessage(chat, null, primary.getId(), pinned, false, false);
                primary.messageOwner.pinned = !pinned;
            }));
        }
        if (sent && full != null && full.can_view_stats) {
            content.addView(sheetRow(context, R.drawable.msg_stats, LocaleController.getString(R.string.Statistics), false, () -> {
                sheet.dismiss();
                presentFragment(new MessageStatisticActivity(primary));
            }));
        }
        if (sent && BuildVars.TIGI_SILENT_POST && !TextUtils.isEmpty(ChatObject.getPublicUsername(chat))) {
            // quote-repost: the user's comment on top, the original as a link preview under it, posted to their channel
            content.addView(sheetRow(context, R.drawable.menu_quote_specific, LocaleController.getString(R.string.NilakRepostComment), false, () -> {
                sheet.dismiss();
                TigiCreateSheet.openCompose(this, "\n\n" + postLink(chat, primary));
            }));
        }
        if (sent) {
            content.addView(sheetRow(context, R.drawable.msg_link, LocaleController.getString(R.string.CopyLink), false, () -> {
                sheet.dismiss();
                AndroidUtilities.addToClipboard(postLink(chat, primary));
                BulletinFactory.of(this).createCopyLinkBulletin(TextUtils.isEmpty(ChatObject.getPublicUsername(chat))).show();
            }));
        }
        content.addView(sheetRow(context, R.drawable.msg_openin, LocaleController.getString(R.string.ViewInChat), false, () -> {
            sheet.dismiss();
            openPostInChat(post, primary);
        }));
        if (!manages && !ChatObject.isNotInChat(chat) && !chat.creator) {
            content.addView(sheetRow(context, R.drawable.msg_leave, LocaleController.getString(R.string.TigiUnfollow), false, () -> {
                sheet.dismiss();
                confirmUnfollow(chat);
            }));
        }
        if (sent && !primary.isOut() && !ChatObject.canPost(chat)) {
            // other people's content must stay reportable (Google Play user-generated content policy)
            content.addView(sheetRow(context, R.drawable.msg_report, LocaleController.getString(R.string.ReportChat), true, () -> {
                sheet.dismiss();
                ReportBottomSheet.openMessage(this, primary);
            }));
        }
        if (primary.canDeleteMessage(false, chat)) {
            content.addView(sheetRow(context, R.drawable.msg_delete, LocaleController.getString(R.string.Delete), true, () -> {
                sheet.dismiss();
                confirmDelete(post, chat);
            }));
        }
        sheet.setCustomView(content);
        showDialog(sheet);
    }

    private static String postLink(TLRPC.Chat chat, MessageObject message) {
        final String username = ChatObject.getPublicUsername(chat);
        return !TextUtils.isEmpty(username)
            ? "https://t.me/" + username + "/" + message.getId()
            : "https://t.me/c/" + chat.id + "/" + message.getId();
    }

    private View sheetTile(Context context, int icon, String text, Runnable action) {
        final LinearLayout tile = new LinearLayout(context);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        final int text1 = Theme.getColor(Theme.key_dialogTextBlack, getResourceProvider());
        tile.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(16), Theme.multAlpha(text1, 0.06f), Theme.multAlpha(text1, 0.12f)));
        final ImageView image = new ImageView(context);
        image.setImageResource(icon);
        image.setColorFilter(new PorterDuffColorFilter(text1, PorterDuff.Mode.SRC_IN));
        tile.addView(image, LayoutHelper.createLinear(24, 24));
        final TextView label = new TextView(context);
        label.setText(text);
        label.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        label.setTypeface(TigiStyle.displayBold());
        label.setTextColor(text1);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        tile.addView(label, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 0));
        tile.setContentDescription(text);
        tile.setOnClickListener(v -> action.run());
        return tile;
    }

    private View sheetRow(Context context, int icon, String text, boolean destructive, Runnable action) {
        final TextView row = new TextView(context);
        final int color = destructive ? Theme.getColor(Theme.key_text_RedBold, getResourceProvider()) : Theme.getColor(Theme.key_dialogTextBlack, getResourceProvider());
        row.setText(text);
        row.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        row.setTextColor(color);
        row.setSingleLine(true);
        row.setEllipsize(TextUtils.TruncateAt.END);
        row.setGravity(Gravity.CENTER_VERTICAL | (LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT));
        final Drawable drawable = context.getResources().getDrawable(icon).mutate();
        drawable.setColorFilter(new PorterDuffColorFilter(destructive ? color : Theme.getColor(Theme.key_dialogIcon, getResourceProvider()), PorterDuff.Mode.SRC_IN));
        drawable.setBounds(0, 0, dp(24), dp(24));
        if (LocaleController.isRTL) {
            row.setCompoundDrawables(null, null, drawable, null);
        } else {
            row.setCompoundDrawables(drawable, null, null, null);
        }
        row.setCompoundDrawablePadding(dp(20));
        row.setPadding(dp(12), 0, dp(12), 0);
        row.setMinHeight(dp(50));
        row.setBackground(Theme.createRadSelectorDrawable(Theme.getColor(Theme.key_listSelector, getResourceProvider()), 12, 12));
        row.setOnClickListener(v -> action.run());
        final LinearLayout.LayoutParams params = LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 50);
        row.setLayoutParams(params);
        return row;
    }

    private void confirmUnfollow(TLRPC.Chat chat) {
        TigiPosting.confirmUnfollow(this, chat, () -> {
            if (appliesFeedFilter()) {
                // the channel's posts leave the feed with it
                for (int i = posts.size() - 1; i >= 0; i--) {
                    if (posts.get(i).chat != null && posts.get(i).chat.id == chat.id) {
                        posts.remove(i);
                    }
                }
                notifyPostsChanged();
            }
        });
    }

    /** Drops posts the user just hid or marked "Not interested" from the screen. */
    protected void removeFilteredPosts() {
        if (!appliesFeedFilter()) {
            return;
        }
        final TigiFeedPrefs.Filter filter = TigiFeedPrefs.filter(currentAccount);
        boolean changed = false;
        for (int i = posts.size() - 1; i >= 0; i--) {
            final FeedPost item = posts.get(i);
            if (item.chat != null && !item.messages.isEmpty() && !item.sponsored && filter.skips(item.chat.id, item.primary().getId())) {
                posts.remove(i);
                changed = true;
            }
        }
        if (changed) {
            notifyPostsChanged();
        }
    }

    /** Undo of hide / not interested: the post comes back with the next refresh. */
    protected void onFeedFilterUndone() {
    }

    private void confirmDelete(FeedPost post, TLRPC.Chat chat) {
        if (getParentActivity() == null) {
            return;
        }
        new org.telegram.ui.ActionBar.AlertDialog.Builder(getParentActivity(), getResourceProvider())
            .setTitle(LocaleController.getString(R.string.TigiDeletePostTitle))
            .setMessage(LocaleController.getString(R.string.TigiDeletePostText))
            .setPositiveButton(LocaleController.getString(R.string.Delete), (dialog, which) -> {
                final ArrayList<Integer> ids = new ArrayList<>();
                for (int i = 0; i < post.messages.size(); i++) {
                    ids.add(post.messages.get(i).getId());
                }
                // the feeds drop the card when the messagesDeleted notification comes back
                getMessagesController().deleteMessages(ids, null, null, -chat.id, 0, true, 0);
            })
            .setNegativeButton(LocaleController.getString(R.string.Cancel), null)
            .makeRed(org.telegram.ui.ActionBar.AlertDialog.BUTTON_POSITIVE)
            .show();
    }

    /** Nilak's share sheet: friends in the app, WhatsApp, any app with the media attached, or the link. */
    protected void sharePost(FeedPost post) {
        if (post == null || post.chat == null || post.messages.isEmpty() || getParentActivity() == null) {
            return;
        }
        TigiShare.show(this, post.chat, post.primary(), post.media.isEmpty() ? null : post.media.get(0), post.text);
    }

    /* adapter */

    /** A row placed between posts (Home: "Suggested for you"); null for none. */
    protected View inlineRow;
    /** It comes after this many posts, or at the end when there are fewer. */
    protected static final int INLINE_ROW_AFTER = 4;
    private static final int VIEW_TYPE_POST = 0;
    private static final int VIEW_TYPE_INLINE = 1;

    /** The adapter position of the inline row, or -1. */
    protected int inlineSlot() {
        if (inlineRow == null || inlineRow.getVisibility() != View.VISIBLE || posts.isEmpty()) {
            return -1;
        }
        return Math.min(INLINE_ROW_AFTER, posts.size());
    }

    protected class FeedAdapter extends RecyclerListView.SelectionAdapter {
        @Override
        public int getItemCount() {
            return posts.size() + (inlineSlot() >= 0 ? 1 : 0);
        }

        @Override
        public int getItemViewType(int position) {
            return position == inlineSlot() ? VIEW_TYPE_INLINE : VIEW_TYPE_POST;
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            return false;
        }

        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            if (viewType == VIEW_TYPE_INLINE && inlineRow != null) {
                if (inlineRow.getParent() instanceof ViewGroup) {
                    ((ViewGroup) inlineRow.getParent()).removeView(inlineRow);
                }
                final FrameLayout holder = new FrameLayout(parent.getContext());
                holder.addView(inlineRow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                holder.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                return new RecyclerListView.Holder(holder);
            }
            final FeedCell cell = new FeedCell(parent.getContext());
            final RecyclerView.LayoutParams params = new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (TigiLilac.on()) {
                params.setMargins(dp(10), dp(6), dp(10), dp(6));
            } else {
                params.setMargins(dp(8), dp(7), dp(8), dp(7));
            }
            cell.setLayoutParams(params);
            return new RecyclerListView.Holder(cell);
        }

        @Override
        public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
            if (!(holder.itemView instanceof FeedCell)) {
                return;
            }
            final int slot = inlineSlot();
            final int index = slot >= 0 && position > slot ? position - 1 : position;
            if (index >= 0 && index < posts.size()) {
                ((FeedCell) holder.itemView).bind(posts.get(index));
            }
        }
    }

    /* cell */

    private static final int MAX_BUTTON_ROWS = 4;

    protected class FeedCell extends LinearLayout {
        private final BackupImageView avatarView;
        private final TextView nameView;
        private final TextView timeView;
        private final FrameLayout mediaFrame;
        private final RecyclerView pager;
        private final LinearLayoutManager pagerManager;
        private final PhotoAdapter photoAdapter = new PhotoAdapter();
        private final TextView counterView;
        private final DotsView dotsView;
        private final ImageView heartButton;
        private final TextView heartCountView;
        private final TextView commentCountView;
        private final ImageView commentButton;
        private final ImageView shareButton;
        private TextView shareCountView;
        private ImageView saveButton;
        private final LinearLayout chipsRow;
        private final android.widget.HorizontalScrollView chipsScroll;
        private final TextView captionView;
        private LinearLayout captionBox;
        private boolean textFirst;
        private final TextView moreView;
        private final TextView statusView;
        private TextView liveBadge;
        private ImageView moreButton;
        private LinearLayout actions;
        private final TextView forwardedView;
        private final LinearLayout fallbackBox;
        // the post's own buttons (links, mini apps, votes), as in the channel
        private final LinearLayout buttonsBox;
        private TigiAttachmentView attachmentView;
        private final TextView fallbackLabel;
        private TextView fallbackOpen;
        FeedPost post;
        private int currentPage;
        private boolean captionExpanded;

        FeedCell(Context context) {
            super(context);
            setOrientation(VERTICAL);
            setBackground(Theme.createRoundRectDrawable(dp(cardRadius()), cardColor()));
            setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(cardRadius() + 2));
                }
            });
            setClipToOutline(true);
            if (TigiLilac.on()) {
                // a soft lilac shadow lifts the card off the page
                setElevation(dp(1.5f));
                if (android.os.Build.VERSION.SDK_INT >= 28) {
                    setOutlineSpotShadowColor(0xFF6A3CB8);
                    setOutlineAmbientShadowColor(0xFF6A3CB8);
                }
            }
            setOnClickListener(v -> {
                if (post != null) {
                    onPostTapped(post, -1);
                }
            });

            final LinearLayout headerRow = new LinearLayout(context);
            headerRow.setOrientation(HORIZONTAL);
            headerRow.setGravity(Gravity.CENTER_VERTICAL);
            headerRow.setPadding(dp(12), dp(8), dp(12), dp(8));
            avatarView = new BackupImageView(context);
            final int avatarSize = TigiLilac.on() ? 36 : 32;
            avatarView.setRoundRadius(dp(avatarSize / 2f));
            headerRow.addView(avatarView, LayoutHelper.createLinear(avatarSize, avatarSize));
            final LinearLayout names = new LinearLayout(context);
            names.setOrientation(VERTICAL);
            nameView = new TextView(context);
            nameView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            nameView.setTypeface(TigiStyle.displayBold());
            nameView.setTextColor(inkColor());
            nameView.setSingleLine(true);
            nameView.setEllipsize(TextUtils.TruncateAt.END);
            timeView = new TextView(context);
            timeView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            timeView.setTextColor(metaColor());
            names.addView(nameView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
            names.addView(timeView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT));
            headerRow.addView(names, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL, 10, 0, 0, 0));
            headerRow.setOnClickListener(v -> {
                if (post != null) {
                    onHeaderClicked(post);
                }
            });
            liveBadge = new TextView(context);
            liveBadge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            liveBadge.setTypeface(AndroidUtilities.bold());
            liveBadge.setTextColor(0xFFFFFFFF);
            liveBadge.setGravity(Gravity.CENTER);
            liveBadge.setPadding(dp(8), 0, dp(8), 0);
            liveBadge.setMinHeight(dp(24));
            liveBadge.setBackground(Theme.createRoundRectDrawable(dp(6), TigiLive.color()));
            liveBadge.setVisibility(GONE);
            liveBadge.setOnClickListener(v -> {
                if (post != null) {
                    TigiLive.watch(TigiFeedBase.this, -post.chat.id);
                }
            });
            headerRow.addView(liveBadge, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 24, Gravity.CENTER_VERTICAL, 6, 0, 0, 0));
            moreButton = new ImageView(context);
            moreButton.setScaleType(ImageView.ScaleType.CENTER);
            moreButton.setImageResource(R.drawable.ic_ab_other);
            moreButton.setColorFilter(new PorterDuffColorFilter(metaColor(), PorterDuff.Mode.SRC_IN));
            moreButton.setContentDescription(LocaleController.getString(R.string.AccDescrMoreOptions));
            moreButton.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), Theme.RIPPLE_MASK_CIRCLE_20DP));
            moreButton.setOnClickListener(v -> {
                if (post != null && post.sponsored) {
                    showSponsoredInfo(post.primary());
                } else {
                    showPostMenu(post, v);
                }
            });
            headerRow.addView(moreButton, LayoutHelper.createLinear(44, 44, Gravity.CENTER_VERTICAL, 4, 0, -8, 0));
            addView(headerRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            statusView = new TextView(context);
            statusView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            statusView.setPadding(dp(12), 0, dp(12), dp(8));
            statusView.setVisibility(GONE);
            statusView.setOnClickListener(v -> {
                if (post != null && !post.messages.isEmpty() && post.primary().isSendError()) {
                    // Telegram's chat has the retry and delete actions for unsent messages
                    openPostInChat(post, post.primary());
                }
            });
            addView(statusView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            forwardedView = new TextView(context);
            forwardedView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            forwardedView.setTextColor(metaColor());
            forwardedView.setSingleLine(true);
            forwardedView.setEllipsize(TextUtils.TruncateAt.END);
            forwardedView.setPadding(dp(12), 0, dp(12), dp(8));
            forwardedView.setVisibility(GONE);
            addView(forwardedView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            // posts the cards can't show: what it is, and the way to the classic chat
            fallbackBox = new LinearLayout(context);
            fallbackBox.setOrientation(HORIZONTAL);
            fallbackBox.setGravity(Gravity.CENTER_VERTICAL);
            fallbackBox.setPadding(dp(14), dp(10), dp(10), dp(10));
            fallbackBox.setBackground(Theme.createRoundRectDrawable(dp(14), Theme.getColor(Theme.key_windowBackgroundGray)));
            fallbackLabel = new TextView(context);
            fallbackLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
            fallbackLabel.setTextColor(inkColor());
            fallbackLabel.setMaxLines(2);
            fallbackLabel.setEllipsize(TextUtils.TruncateAt.END);
            fallbackBox.addView(fallbackLabel, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
            fallbackOpen = new TextView(context);
            fallbackOpen.setText(LocaleController.getString(R.string.ViewInChat));
            fallbackOpen.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            fallbackOpen.setTypeface(AndroidUtilities.bold());
            fallbackOpen.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText));
            fallbackOpen.setGravity(Gravity.CENTER);
            fallbackOpen.setMinHeight(dp(44));
            fallbackOpen.setPadding(dp(10), 0, dp(6), 0);
            fallbackBox.addView(fallbackOpen, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
            fallbackBox.setOnClickListener(v -> {
                if (post != null && !post.messages.isEmpty()) {
                    if (post.sponsored) {
                        openSponsored(post.primary());
                    } else {
                        openPostInChat(post, post.primary());
                    }
                }
            });
            fallbackBox.setVisibility(GONE);
            addView(fallbackBox, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 12, 0, 12, 8));

            // polls, music and voice, documents and link previews shown in the card itself
            attachmentView = new TigiAttachmentView(context, TigiFeedBase.this);
            addView(attachmentView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            mediaFrame = new FrameLayout(context);
            pager = new RecyclerView(context);
            pagerManager = new LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false);
            pager.setLayoutManager(pagerManager);
            pager.setAdapter(photoAdapter);
            pager.setOverScrollMode(OVER_SCROLL_NEVER);
            new PagerSnapHelper().attachToRecyclerView(pager);
            pager.addOnScrollListener(new RecyclerView.OnScrollListener() {
                @Override
                public void onScrolled(RecyclerView recyclerView, int dx, int dy) {
                    final int page = pagerManager.findFirstCompletelyVisibleItemPosition();
                    if (page >= 0 && page != currentPage) {
                        currentPage = page;
                        updatePageIndicators();
                        // swiped to another photo or video of the album
                        TigiFeedBase.this.listView.post(TigiFeedBase.this::checkAutoplay);
                    }
                }
            });
            mediaFrame.addView(pager, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

            counterView = new TextView(context);
            counterView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            counterView.setTypeface(AndroidUtilities.bold());
            counterView.setTextColor(0xFFFFFFFF);
            counterView.setGravity(Gravity.CENTER);
            counterView.setPadding(dp(12), 0, dp(12), 0);
            counterView.setBackground(Theme.createRoundRectDrawable(dp(14), 0xCC111827));
            mediaFrame.addView(counterView, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, 28, Gravity.TOP | Gravity.RIGHT, 0, 12, 12, 0));

            addView(mediaFrame, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 200));

            dotsView = new DotsView(context);
            addView(dotsView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 20));

            actions = new LinearLayout(context);
            actions.setOrientation(HORIZONTAL);
            actions.setGravity(Gravity.CENTER_VERTICAL);
            actions.setPadding(dp(6), 0, dp(6), 0);

            heartButton = new ImageView(context);
            heartButton.setScaleType(ImageView.ScaleType.CENTER);
            heartButton.setContentDescription(LocaleController.getString(R.string.TigiLike));
            heartButton.setOnClickListener(v -> {
                if (post == null) {
                    return;
                }
                toggleHeart(post, true);
            });
            heartButton.setOnLongClickListener(v -> {
                if (post != null) {
                    final int[] location = new int[2];
                    heartButton.getLocationOnScreen(location);
                    showReactionPicker(post, location[0] + heartButton.getWidth() / 2f, location[1], actions);
                }
                return true;
            });
            actions.addView(heartButton, LayoutHelper.createLinear(48, 48));
            heartCountView = makeCountView(context);
            actions.addView(heartCountView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL, 0, 0, 12, 0));

            commentButton = new ImageView(context);
            commentButton.setScaleType(ImageView.ScaleType.CENTER);
            commentButton.setImageResource(R.drawable.tigi_comment_24);
            commentButton.setContentDescription(LocaleController.getString(R.string.TigiComments));
            commentButton.setColorFilter(new PorterDuffColorFilter(inkColor(), PorterDuff.Mode.SRC_IN));
            commentButton.setOnClickListener(v -> {
                if (post != null && !post.messages.isEmpty()) {
                    openComments(post);
                }
            });
            actions.addView(commentButton, LayoutHelper.createLinear(48, 48));
            commentCountView = makeCountView(context);
            actions.addView(commentCountView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL, 0, 0, 12, 0));

            shareButton = new ImageView(context);
            shareButton.setScaleType(ImageView.ScaleType.CENTER);
            shareButton.setImageResource(R.drawable.tigi_share_24);
            shareButton.setContentDescription(LocaleController.getString(R.string.ShareFile));
            shareButton.setColorFilter(new PorterDuffColorFilter(inkColor(), PorterDuff.Mode.SRC_IN));
            shareButton.setOnClickListener(v -> {
                if (post != null) {
                    sharePost(post);
                }
            });
            actions.addView(shareButton, LayoutHelper.createLinear(48, 48));
            // how many times the post was shared (Telegram counts forwards)
            shareCountView = makeCountView(context);
            actions.addView(shareCountView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL, 0, 0, 12, 0));
            // save on the far side, Instagram-style
            actions.addView(new View(context), LayoutHelper.createLinear(0, 48, 1f));
            saveButton = new ImageView(context);
            saveButton.setScaleType(ImageView.ScaleType.CENTER);
            saveButton.setOnClickListener(v -> {
                if (post == null || post.messages.isEmpty() || post.chat == null || post.primary().getId() <= 0) {
                    return;
                }
                final boolean nowSaved = TigiFeedPrefs.toggleSaved(currentAccount, post.chat.id, post.primary().getId());
                bindSave();
                BulletinFactory.of(TigiFeedBase.this).createSimpleBulletin(R.raw.msg_stories_saved, LocaleController.getString(nowSaved ? R.string.TigiSavedDone : R.string.TigiUnsavedDone)).show();
            });
            actions.addView(saveButton, LayoutHelper.createLinear(48, 48));
            buttonsBox = new LinearLayout(context);
            buttonsBox.setOrientation(VERTICAL);
            buttonsBox.setVisibility(GONE);
            addView(buttonsBox, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 12, 4, 12, 2));
            addView(actions, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48));

            chipsRow = new LinearLayout(context);
            chipsRow.setOrientation(HORIZONTAL);
            chipsRow.setPadding(dp(12), 0, dp(12), dp(12));
            // every reaction of the post, like under a channel post; scrolls sideways when there are many
            chipsScroll = new android.widget.HorizontalScrollView(context);
            chipsScroll.setHorizontalScrollBarEnabled(false);
            chipsScroll.setOverScrollMode(OVER_SCROLL_NEVER);
            chipsScroll.addView(chipsRow, new android.widget.FrameLayout.LayoutParams(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

            captionBox = new LinearLayout(context);
            captionBox.setOrientation(VERTICAL);
            captionBox.setPadding(dp(12), dp(2), dp(12), dp(12));
            captionView = new TigiEmojiTextView(context);
            captionView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
            captionView.setTextColor(inkColor());
            captionView.setLineSpacing(dp(2), 1f);
            captionView.setLinkTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteLinkText));
            captionView.setMovementMethod(captionLinks);
            // a tap that is not on a link opens or closes a long caption
            captionView.setOnClickListener(v -> {
                if (post != null && FeedCell.this.moreView.getVisibility() == VISIBLE) {
                    onPostTapped(post, -1);
                }
            });
            // long-press on the text reacts with any emoji, as long-press on a photo does
            final float[] lastTouch = new float[2];
            captionView.setOnTouchListener((v, event) -> {
                lastTouch[0] = event.getRawX();
                lastTouch[1] = event.getRawY();
                return false;
            });
            captionView.setOnLongClickListener(v -> {
                if (post == null || post.sponsored || post.messages.isEmpty()) {
                    return false;
                }
                showReactionPicker(post, lastTouch[0], lastTouch[1], textFirst ? actions : null);
                return true;
            });
            captionBox.addView(captionView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
            moreView = new TextView(context);
            moreView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            moreView.setTypeface(AndroidUtilities.bold());
            moreView.setTextColor(TigiStyle.accent());
            moreView.setPadding(0, dp(4), 0, dp(4));
            moreView.setVisibility(GONE);
            // "See more" opens the whole text inside the card and "See less" folds it again
            moreView.setOnClickListener(v -> {
                if (post == null) {
                    return;
                }
                post.captionExpanded = captionExpanded = !captionExpanded;
                updateCaption();
            });
            captionBox.addView(moreView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
            addView(captionBox, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
            // emoji reaction chips sit under the caption
            addView(chipsScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }

        void updateColors() {
            setBackground(Theme.createRoundRectDrawable(dp(cardRadius()), cardColor()));
            final int text = inkColor();
            final int gray = metaColor();
            nameView.setTextColor(text);
            timeView.setTextColor(gray);
            heartCountView.setTextColor(text);
            commentCountView.setTextColor(text);
            if (shareCountView != null) {
                shareCountView.setTextColor(text);
            }
            captionView.setTextColor(text);
            moreView.setTextColor(TigiStyle.accent());
            commentButton.setColorFilter(new PorterDuffColorFilter(text, PorterDuff.Mode.SRC_IN));
            shareButton.setColorFilter(new PorterDuffColorFilter(text, PorterDuff.Mode.SRC_IN));
            bindSave();
            forwardedView.setTextColor(gray);
            fallbackLabel.setTextColor(text);
            fallbackBox.setBackground(Theme.createRoundRectDrawable(dp(14), Theme.getColor(Theme.key_windowBackgroundGray)));
            captionView.setLinkTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteLinkText));
            for (int i = 0; i < pager.getChildCount(); i++) {
                pager.getChildAt(i).setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));
            }
            pager.getRecycledViewPool().clear();
            dotsView.invalidate();
            bindActions();
        }

        private TextView makeCountView(Context context) {
            final TextView view = new TextView(context);
            view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
            view.setTypeface(TigiStyle.displayBold());
            view.setTextColor(inkColor());
            return view;
        }

        PhotoPage visiblePage() {
            if (post == null || post.media.isEmpty() || mediaFrame.getVisibility() != VISIBLE) {
                return null;
            }
            final View view = pagerManager.findViewByPosition(currentPage);
            return view instanceof PhotoPage ? (PhotoPage) view : null;
        }

        boolean hosts(MessageObject message) {
            return post != null && message != null && post.media.contains(message);
        }

        boolean isOverMultiPhoto(MotionEvent ev) {
            if (post == null || post.media.size() < 2 || mediaFrame.getVisibility() != VISIBLE) {
                return false;
            }
            final int[] location = new int[2];
            mediaFrame.getLocationOnScreen(location);
            final float x = ev.getRawX();
            final float y = ev.getRawY();
            return x >= location[0] && x <= location[0] + mediaFrame.getWidth() && y >= location[1] && y <= location[1] + mediaFrame.getHeight();
        }

        /** The inline keyboard of the post: a link opens like in the chat (mini apps included), other buttons in the chat. */
        private void bindButtons(FeedPost post) {
            buttonsBox.removeAllViews();
            MessageObject owner = null;
            for (int i = 0; i < post.messages.size(); i++) {
                final MessageObject candidate = post.messages.get(i);
                if (candidate.messageOwner != null && candidate.messageOwner.reply_markup instanceof TLRPC.TL_replyInlineMarkup) {
                    owner = candidate;
                    break;
                }
            }
            if (owner == null) {
                buttonsBox.setVisibility(GONE);
                return;
            }
            final MessageObject message = owner;
            final Context context = getContext();
            final ArrayList<org.telegram.tgnet.tl.TL_keyboard.KeyboardInlineButtonRow> rows = ((TLRPC.TL_replyInlineMarkup) message.messageOwner.reply_markup).rows;
            for (int r = 0; r < rows.size() && r < MAX_BUTTON_ROWS; r++) {
                final LinearLayout line = new LinearLayout(context);
                line.setOrientation(HORIZONTAL);
                final ArrayList<org.telegram.tgnet.tl.TL_keyboard.KeyboardInlineButton> buttons = rows.get(r).buttons;
                for (int b = 0; b < buttons.size(); b++) {
                    final org.telegram.tgnet.tl.TL_keyboard.KeyboardInlineButton button = buttons.get(b);
                    final TextView view = new TextView(context);
                    final String url = button.type instanceof org.telegram.tgnet.tl.TL_keyboard.TL_inlineButtonTypeUrl
                        ? ((org.telegram.tgnet.tl.TL_keyboard.TL_inlineButtonTypeUrl) button.type).url : null;
                    final boolean isLink = !TextUtils.isEmpty(url);
                    view.setText(button.text);
                    view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
                    view.setTypeface(TigiStyle.displayBold());
                    view.setTextColor(TigiStyle.accent());
                    view.setGravity(Gravity.CENTER);
                    view.setSingleLine(true);
                    view.setEllipsize(TextUtils.TruncateAt.END);
                    view.setPadding(dp(14), 0, dp(isLink ? 10 : 14), 0);
                    if (isLink) {
                        // A small "opens a link" mark after the text
                        final android.graphics.drawable.Drawable mark = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.msg_openin).mutate();
                        mark.setColorFilter(new android.graphics.PorterDuffColorFilter(TigiStyle.accent(), android.graphics.PorterDuff.Mode.SRC_IN));
                        mark.setBounds(0, 0, dp(BUTTON_LINK_ICON), dp(BUTTON_LINK_ICON));
                        view.setCompoundDrawables(LocaleController.isRTL ? mark : null, null, LocaleController.isRTL ? null : mark, null);
                        view.setCompoundDrawablePadding(dp(4));
                    }
                    // The channel's own buttons as light outlined chips, so they don't outweigh the post
                    final android.graphics.drawable.GradientDrawable outline = new android.graphics.drawable.GradientDrawable();
                    outline.setCornerRadius(dp(BUTTON_HEIGHT / 2f));
                    outline.setStroke(dp(1), Theme.multAlpha(TigiStyle.accent(), 0.35f));
                    view.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Theme.multAlpha(TigiStyle.accent(), 0.15f)), outline, null));
                    view.setOnClickListener(v -> {
                        if (isLink) {
                            org.telegram.messenger.browser.Browser.openUrl(getParentActivity(), url);
                        } else {
                            // callbacks, games, payments and the rest work in the chat, as in Telegram
                            openPostInChat(post, message);
                        }
                    });
                    if (buttons.size() == 1) {
                        // A single button reads as a light link at the start, like "View 3 replies"
                        line.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
                        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
                        view.setPadding(dp(6), 0, dp(6), 0);
                        final android.graphics.drawable.GradientDrawable mask = new android.graphics.drawable.GradientDrawable();
                        mask.setColor(0xFFFFFFFF);
                        mask.setCornerRadius(dp(8));
                        view.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Theme.multAlpha(TigiStyle.accent(), 0.15f)), null, mask));
                        line.addView(view, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, BUTTON_HEIGHT, -6, 0, 0, 0));
                    } else {
                        line.addView(view, LayoutHelper.createLinear(0, BUTTON_HEIGHT, 1f, b == 0 ? 0 : 3, 0, b == buttons.size() - 1 ? 0 : 3, 0));
                    }
                }
                buttonsBox.addView(line, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, BUTTON_HEIGHT, 0, r == 0 ? 0 : 6, 0, 0));
            }
            buttonsBox.setVisibility(VISIBLE);
        }

        void bind(FeedPost post) {
            this.post = post;
            if (post == null || post.messages.isEmpty()) {
                return;
            }
            if (post.sponsored) {
                buttonsBox.setVisibility(GONE);
                bindSponsored(post);
                return;
            }
            bindButtons(post);
            actions.setVisibility(VISIBLE);
            fallbackOpen.setText(LocaleController.getString(R.string.ViewInChat));
            styleFallback(false);
            moreButton.setContentDescription(LocaleController.getString(R.string.AccDescrMoreOptions));
            currentPage = 0;
            captionExpanded = post.captionExpanded;
            // A sponsored card turns the time into a "Sponsored" tag; a post shows its time plainly
            timeView.setBackground(null);
            timeView.setPadding(0, 0, 0, 0);
            timeView.setTextColor(metaColor());

            final AvatarDrawable avatarDrawable = new AvatarDrawable();
            if (post.author != null) {
                avatarDrawable.setInfo(currentAccount, post.author);
                avatarView.setForUserOrChat(post.author, avatarDrawable);
                nameView.setText(UserObject.getUserName(post.author));
            } else {
                avatarDrawable.setInfo(currentAccount, post.chat);
                avatarView.setForUserOrChat(post.chat, avatarDrawable);
                nameView.setText(post.chat.title);
            }
            timeView.setText(LocaleController.stringForMessageListDate(post.date));
            if (TigiLive.isLive(currentAccount, -post.chat.id)) {
                liveBadge.setText(TigiLive.badgeText(currentAccount, post.chat));
                liveBadge.setContentDescription(LocaleController.getString(R.string.TigiLiveJoin));
                liveBadge.setVisibility(VISIBLE);
            } else {
                liveBadge.setVisibility(GONE);
            }

            if (post.media.isEmpty()) {
                mediaFrame.setVisibility(GONE);
                dotsView.setVisibility(GONE);
            } else {
                mediaFrame.setVisibility(VISIBLE);
                final int width = Math.min(AndroidUtilities.displaySize.x, AndroidUtilities.displaySize.y) - dp(16);
                final MessageObject first = post.media.get(0);
                float ratio = mediaRatio(first);
                ratio = Math.max(0.8f, Math.min(1.91f, ratio));
                final LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) mediaFrame.getLayoutParams();
                // Tall media is cropped so a post never fills the whole screen
                params.height = Math.min((int) (width / ratio), (int) (AndroidUtilities.displaySize.y * MAX_MEDIA_SCREEN_SHARE));
                mediaFrame.setLayoutParams(params);
                photoAdapter.setItems(post.media);
                pager.scrollToPosition(0);
                dotsView.setVisibility(post.media.size() > 1 ? VISIBLE : GONE);
                updatePageIndicators();
            }

            MessageObject attached = null;
            if (post.media.isEmpty()) {
                for (int i = 0; i < post.messages.size() && attached == null; i++) {
                    if (TigiAttachmentView.kindOf(post.messages.get(i)) != TigiAttachmentView.KIND_NONE) {
                        attached = post.messages.get(i);
                    }
                }
            }
            if (attached != null && attachmentView.bind(attached)) {
                fallbackBox.setVisibility(GONE);
            } else {
                attachmentView.setVisibility(GONE);
                if (post.media.isEmpty() && !TextUtils.isEmpty(post.fallback)) {
                    fallbackLabel.setText(post.fallback);
                    fallbackBox.setVisibility(VISIBLE);
                } else {
                    fallbackBox.setVisibility(GONE);
                }
            }
            final MessageObject first = post.primary();
            final String forwardedFrom = first.isForwarded() ? first.getForwardedName() : null;
            if (!TextUtils.isEmpty(forwardedFrom)) {
                forwardedView.setText(LocaleController.getString(R.string.ForwardedFrom) + " " + forwardedFrom);
                forwardedView.setVisibility(VISIBLE);
            } else {
                forwardedView.setVisibility(GONE);
            }

            // a text-only post reads like a tweet: the text right under the name, larger, then the actions
            placeCaption(post.media.isEmpty() && TextUtils.isEmpty(post.fallback));
            updateCaption();
            bindActions();
            bindStatus();
        }

        private void placeCaption(boolean first) {
            if (textFirst == first) {
                // A recycled card keeps its place; the size still follows the layout
                captionView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, first ? 17 : 15);
                return;
            }
            textFirst = first;
            removeView(captionBox);
            if (first) {
                // text first, then a link preview (if any), then the actions
                addView(captionBox, indexOfChild(attachmentView), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
                captionBox.setPadding(dp(14), 0, dp(14), dp(6));
                captionView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17);
            } else {
                addView(captionBox, indexOfChild(chipsScroll), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
                captionBox.setPadding(dp(12), dp(2), dp(12), dp(12));
                captionView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
            }
        }

        private void bindSponsored(FeedPost post) {
            final MessageObject message = post.primary();
            currentPage = 0;
            captionExpanded = post.captionExpanded;
            final AvatarDrawable avatarDrawable = new AvatarDrawable();
            avatarDrawable.setInfo(currentAccount, post.chat);
            if (message.sponsoredPhoto != null) {
                final TLRPC.PhotoSize size = FileLoader.getClosestPhotoSizeWithSize(message.sponsoredPhoto.sizes, dp(32));
                avatarView.setImage(ImageLocation.getForPhoto(size, message.sponsoredPhoto), "32_32", avatarDrawable, null);
            } else {
                avatarView.setImageDrawable(avatarDrawable);
            }
            nameView.setText(!TextUtils.isEmpty(message.sponsoredTitle) ? message.sponsoredTitle : LocaleController.getString(R.string.SponsoredMessage2));
            timeView.setText(LocaleController.getString(R.string.SponsoredMessage2));
            timeView.setTextColor(TigiStyle.accent());
            timeView.setPadding(dp(7), dp(1), dp(7), dp(1));
            timeView.setBackground(Theme.createRoundRectDrawable(dp(6), Theme.multAlpha(TigiStyle.accent(), 0.12f)));
            liveBadge.setVisibility(GONE);
            statusView.setVisibility(GONE);
            forwardedView.setVisibility(GONE);
            mediaFrame.setVisibility(GONE);
            dotsView.setVisibility(GONE);
            actions.setVisibility(GONE);
            chipsRow.setVisibility(GONE);
            moreButton.setContentDescription(LocaleController.getString(R.string.SponsoredMessageInfo));
            // The box under the ad names where its button leads, beside the one button
            fallbackLabel.setText(sponsoredDestination(message.sponsoredUrl));
            fallbackOpen.setText(sentenceCase(!TextUtils.isEmpty(message.sponsoredButtonText) ? message.sponsoredButtonText : LocaleController.getString(R.string.TigiSponsoredOpen)));
            fallbackBox.setVisibility(TextUtils.isEmpty(message.sponsoredUrl) ? GONE : VISIBLE);
            attachmentView.setVisibility(GONE);
            // An ad reads like a post: its text first, then one bar with where it leads and its button
            placeCaption(true);
            captionView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f);
            styleFallback(true);
            updateCaption();
            logSponsoredView(message);
        }

        /** Where an ad leads: "@name" for a channel or bot link, otherwise the website's address */
        private String sponsoredDestination(String url) {
            if (!TextUtils.isEmpty(url)) {
                final android.net.Uri uri = android.net.Uri.parse(url);
                final String host = uri.getHost();
                if ("t.me".equalsIgnoreCase(host) || "telegram.me".equalsIgnoreCase(host)) {
                    final java.util.List<String> path = uri.getPathSegments();
                    if (!path.isEmpty() && !path.get(0).startsWith("+") && !"joinchat".equals(path.get(0))) {
                        return "@" + path.get(0);
                    }
                } else if (!TextUtils.isEmpty(host)) {
                    return host.startsWith("www.") ? host.substring(4) : host;
                }
            }
            return LocaleController.getString(R.string.SponsoredMessage2);
        }

        /** "VIEW CHANNEL" reads as "View channel" */
        private String sentenceCase(String text) {
            if (TextUtils.isEmpty(text) || !text.equals(text.toUpperCase())) {
                return text;
            }
            final String lower = text.toLowerCase();
            return lower.substring(0, 1).toUpperCase() + lower.substring(1);
        }

        /**
         * The box under a card: for posts the cards can't show, a quiet "View in chat" link above the content; for
         * an ad, a bar under its text with a filled button
         */
        private void styleFallback(boolean isAd) {
            removeView(fallbackBox);
            addView(fallbackBox, isAd ? indexOfChild(captionBox) + 1 : indexOfChild(forwardedView) + 1);
            fallbackBox.setPadding(dp(14), dp(isAd ? 8 : 10), dp(isAd ? 8 : 10), dp(isAd ? 8 : 10));
            fallbackBox.setBackground(Theme.createRoundRectDrawable(dp(14), isAd ? Theme.multAlpha(TigiStyle.accent(), 0.07f) : Theme.getColor(Theme.key_windowBackgroundGray)));
            fallbackLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, isAd ? 14 : 15);
            fallbackLabel.setTextColor(isAd ? metaColor() : inkColor());
            fallbackLabel.setSingleLine(isAd);
            fallbackOpen.setTextColor(isAd ? 0xFFFFFFFF : Theme.getColor(Theme.key_windowBackgroundWhiteBlueText));
            fallbackOpen.setBackground(isAd ? TigiStyle.primaryPill(AD_BUTTON_HEIGHT / 2) : null);
            fallbackOpen.setMinHeight(dp(isAd ? AD_BUTTON_HEIGHT : 44));
            fallbackOpen.setPadding(dp(isAd ? 16 : 10), 0, dp(isAd ? 16 : 6), 0);
            final ViewGroup.LayoutParams params = fallbackOpen.getLayoutParams();
            params.height = isAd ? dp(AD_BUTTON_HEIGHT) : ViewGroup.LayoutParams.WRAP_CONTENT;
            fallbackOpen.setLayoutParams(params);
        }

        void bindStatus() {
            if (post == null || post.messages.isEmpty()) {
                statusView.setVisibility(GONE);
                return;
            }
            final MessageObject message = post.primary();
            if (message.isSendError()) {
                statusView.setVisibility(VISIBLE);
                statusView.setTextColor(Theme.getColor(Theme.key_text_RedRegular));
                statusView.setText(LocaleController.getString(R.string.TigiPostFailed));
            } else if (message.isSending()) {
                statusView.setVisibility(VISIBLE);
                statusView.setTextColor(metaColor());
                statusView.setText(LocaleController.getString(R.string.TigiPostSending));
            } else {
                statusView.setVisibility(GONE);
            }
        }

        private void updateCaption() {
            if (post == null || TextUtils.isEmpty(post.text)) {
                captionView.setVisibility(GONE);
                moreView.setVisibility(GONE);
                return;
            }
            captionView.setVisibility(VISIBLE);
            final boolean full = captionExpanded || expandsCaptions();
            final int maxLines = textFirst ? CAPTION_LINES * 2 : CAPTION_LINES;
            captionView.setMaxLines(full ? Integer.MAX_VALUE : maxLines);
            captionView.setEllipsize(full ? null : TextUtils.TruncateAt.END);
            captionView.setText(post.text);
            moreView.setVisibility(GONE);
            if (expandsCaptions()) {
                return;
            }
            if (captionExpanded) {
                moreView.setText(LocaleController.getString(R.string.NilakSeeLess));
                moreView.setVisibility(VISIBLE);
                return;
            }
            captionView.post(() -> {
                if (post == null || post.text == null || captionExpanded) {
                    return;
                }
                // measure the whole text at the card's width: more lines than shown means it is cut
                final int width = captionView.getWidth() - captionView.getPaddingLeft() - captionView.getPaddingRight();
                if (width <= 0) {
                    return;
                }
                final android.text.StaticLayout measured = android.text.StaticLayout.Builder
                    .obtain(post.text, 0, post.text.length(), captionView.getPaint(), width)
                    .setLineSpacing(captionView.getLineSpacingExtra(), captionView.getLineSpacingMultiplier())
                    .build();
                final boolean truncated = measured.getLineCount() > maxLines;
                moreView.setText(LocaleController.getString(R.string.NilakSeeMore));
                moreView.setVisibility(truncated ? VISIBLE : GONE);
            });
        }

        private void updatePageIndicators() {
            final int count = post == null ? 0 : post.media.size();
            counterView.setVisibility(count > 1 ? VISIBLE : GONE);
            counterView.setText(LocaleController.formatString(R.string.TigiPageCounter, currentPage + 1, count));
            dotsView.set(count, currentPage);
        }

        void bindActions() {
            if (post == null || post.messages.isEmpty() || post.sponsored) {
                return;
            }
            bindSave();
            final MessageObject message = post.primary();
            final ReactionsLayoutInBubble.VisibleReaction like = likeReaction(post);
            final boolean liked = likeChosen(post);
            heartButton.setImageResource(liked ? R.drawable.tigi_heart_filled_24 : R.drawable.tigi_heart_outline_24);
            heartButton.setContentDescription(LocaleController.getString(liked ? R.string.TigiUnlike : R.string.TigiLike));
            if (liked) {
                heartButton.clearColorFilter();
            } else {
                heartButton.setColorFilter(new PorterDuffColorFilter(inkColor(), PorterDuff.Mode.SRC_IN));
            }
            final int hearts = countOf(message, like);
            heartCountView.setText(hearts > 0 ? LocaleController.formatShortNumber(hearts, null) : "");
            final int comments = message.messageOwner.replies != null ? message.messageOwner.replies.replies : 0;
            commentCountView.setText(comments > 0 ? LocaleController.formatShortNumber(comments, null) : "");
            // what this post does not allow looks off (grey); a tap still says why
            final boolean commentsOn = message.messageOwner.replies != null && message.messageOwner.replies.comments
                || post.chat != null && ChatObject.canChangeChatInfo(post.chat);
            commentButton.setAlpha(commentsOn ? 1f : 0.32f);
            commentCountView.setAlpha(commentsOn ? 1f : 0.32f);
            final boolean reactionsOn = like != null;
            heartButton.setAlpha(reactionsOn ? 1f : 0.32f);
            heartCountView.setAlpha(reactionsOn ? 1f : 0.32f);
            if (shareCountView != null) {
                final int shares = message.messageOwner.forwards;
                shareCountView.setText(shares > 0 ? LocaleController.formatShortNumber(shares, null) : "");
            }

            // the post's other reactions under the caption (the Like reaction is counted on the Like button), then
            // a button for the full reaction bar
            chipsRow.removeAllViews();
            if (message.messageOwner.reactions != null) {
                for (int i = 0; i < message.messageOwner.reactions.results.size(); i++) {
                    final TLRPC.ReactionCount count = message.messageOwner.reactions.results.get(i);
                    final ReactionsLayoutInBubble.VisibleReaction visible = ReactionsLayoutInBubble.VisibleReaction.fromTL(count.reaction);
                    final boolean isPaid = count.reaction instanceof TLRPC.TL_reactionPaid;
                    if (count.count <= 0 || sameReaction(visible, like) || (!isPaid && visible.emojicon == null && visible.documentId == 0)) {
                        continue;
                    }
                    final TigiEmojiTextView chip = reactionChip(count.chosen);
                    chip.setTag(visible);
                    final CharSequence count_ = " " + LocaleController.formatShortNumber(count.count, null);
                    if (visible.documentId != 0) {
                        final android.text.SpannableStringBuilder text = new android.text.SpannableStringBuilder("😀");
                        text.setSpan(new org.telegram.ui.Components.AnimatedEmojiSpan(visible.documentId, chip.getPaint().getFontMetricsInt()),
                            0, text.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        text.append(count_);
                        chip.setText(text);
                    } else {
                        chip.setText((isPaid ? "⭐" : visible.emojicon) + count_);
                    }
                    if (!isPaid) {
                        chip.setOnClickListener(v -> {
                            if (post != null) {
                                applyReaction(post, visible, false, false, true);
                            }
                        });
                    }
                    chipsRow.addView(chip, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 30, 0, 0, 6, 0));
                }
            }
            if (like != null) {
                final TigiEmojiTextView add = reactionChip(false);
                add.setText("🙂＋");
                add.setContentDescription(LocaleController.getString(R.string.TigiAddReaction));
                add.setOnClickListener(v -> {
                    if (post != null) {
                        final int[] location = new int[2];
                        v.getLocationOnScreen(location);
                        showReactionPicker(post, location[0] + v.getWidth() / 2f, location[1], v);
                    }
                });
                chipsRow.addView(add, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 30, 0, 0, 6, 0));
            }
            chipsRow.setVisibility(chipsRow.getChildCount() > 0 ? VISIBLE : GONE);
        }

        private TigiEmojiTextView reactionChip(boolean chosen) {
            final TigiEmojiTextView chip = new TigiEmojiTextView(getContext());
            chip.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            chip.setTypeface(TigiStyle.displayBold());
            chip.setTextColor(chosen ? TigiStyle.accent() : inkColor());
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(11), 0, dp(11), 0);
            chip.setBackground(Theme.createRoundRectDrawable(dp(15), chosen
                ? Theme.multAlpha(TigiStyle.accent(), 0.18f) : Theme.getColor(Theme.key_windowBackgroundGray)));
            return chip;
        }

        void bindSave() {
            if (saveButton == null) {
                return;
            }
            final boolean saved = post != null && !post.messages.isEmpty() && post.chat != null && TigiFeedPrefs.isSaved(currentAccount, post.chat.id, post.primary().getId());
            saveButton.setImageResource(saved ? R.drawable.tigi_save_filled_24 : R.drawable.tigi_save_24);
            saveButton.setColorFilter(new PorterDuffColorFilter(saved ? TigiStyle.accent() : inkColor(), PorterDuff.Mode.SRC_IN));
            saveButton.setContentDescription(LocaleController.getString(saved ? R.string.TigiUnsave : R.string.TigiSave));
            saveButton.setVisibility(post != null && post.primary().getId() > 0 ? VISIBLE : GONE);
        }

        /** The centre of the reaction under the card, in window coordinates: the Like button or the reaction's chip. */
        boolean reactionCenter(ReactionsLayoutInBubble.VisibleReaction reaction, int[] out) {
            View target = null;
            int x = 0;
            if (sameReaction(reaction, likeReaction(post))) {
                target = heartButton;
                x = heartButton.getWidth() / 2;
            } else {
                for (int i = 0; i < chipsRow.getChildCount(); i++) {
                    final View child = chipsRow.getChildAt(i);
                    if (child.getTag() instanceof ReactionsLayoutInBubble.VisibleReaction && sameReaction(reaction, (ReactionsLayoutInBubble.VisibleReaction) child.getTag()) && child instanceof TextView && ((TextView) child).getLayout() != null) {
                        // the emoji is the chip's first character
                        final TextView chip = (TextView) child;
                        target = chip;
                        x = (int) (chip.getCompoundPaddingLeft() + chip.getLayout().getPrimaryHorizontal(0) + chip.getTextSize() / 2f);
                        break;
                    }
                }
            }
            if (target == null || !target.isAttachedToWindow() || target.getHeight() == 0) {
                return false;
            }
            target.getLocationInWindow(out);
            out[0] += x;
            out[1] += target.getHeight() / 2;
            return true;
        }

        /** Double tap likes the post; on a liked post it plays the Like animation again. */
        private void onPhotoDoubleTap() {
            if (post == null) {
                return;
            }
            if (!likeChosen(post)) {
                toggleHeart(post, true);
            } else {
                playReactionEffect(post, likeReaction(post));
            }
        }

        private void onPhotoTap(int position) {
            if (post != null) {
                onPostTapped(post, position);
            }
        }

        private void onPhotoLongPress(float rawX, float rawY) {
            if (post != null) {
                showReactionPicker(post, rawX, rawY, actions);
            }
        }

        private class PhotoAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
            private final ArrayList<MessageObject> items = new ArrayList<>();

            void setItems(ArrayList<MessageObject> list) {
                items.clear();
                items.addAll(list);
                notifyDataSetChanged();
            }

            @Override
            public int getItemCount() {
                return items.size();
            }

            @Override
            public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
                final PhotoPage page = new PhotoPage(parent.getContext());
                page.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                return new RecyclerView.ViewHolder(page) {};
            }

            @Override
            public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
                ((PhotoPage) holder.itemView).bind(items.get(position), position);
            }
        }

        private class PhotoPage extends FrameLayout {
            private final BackupImageView imageView;
            private final ImageView playView;
            private final ImageView muteButton;
            private final ImageView fullscreenButton;
            private final TextView durationView;
            private ImageView soundFlash;
            private int position;
            MessageObject message;

            PhotoPage(Context context) {
                super(context);
                setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));
                imageView = new BackupImageView(context);
                addView(imageView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
                // index 1 is kept free for the player's TextureView (above the image, below the controls)
                playView = new ImageView(context);
                playView.setScaleType(ImageView.ScaleType.CENTER);
                playView.setImageResource(R.drawable.tigi_play_24);
                playView.setBackground(Theme.createRoundRectDrawable(dp(30), 0x99111827));
                playView.setVisibility(GONE);
                playView.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                addView(playView, LayoutHelper.createFrame(60, 60, Gravity.CENTER));

                muteButton = makeControl(context, R.drawable.media_unmute);
                muteButton.setOnClickListener(v -> toggleMute());
                addView(muteButton, LayoutHelper.createFrame(36, 36, Gravity.BOTTOM | Gravity.RIGHT, 0, 0, 10, 10));

                durationView = new TextView(context);
                durationView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
                durationView.setTypeface(AndroidUtilities.bold());
                durationView.setTextColor(0xFFFFFFFF);
                durationView.setPadding(dp(8), dp(3), dp(8), dp(3));
                durationView.setBackground(Theme.createRoundRectDrawable(dp(10), 0x99111827));
                durationView.setVisibility(GONE);
                durationView.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                addView(durationView, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP | Gravity.LEFT, 10, 10, 0, 0));

                fullscreenButton = makeControl(context, R.drawable.msg_expand);
                fullscreenButton.setContentDescription(LocaleController.getString(R.string.AccDescrOpenInPhotoViewer));
                fullscreenButton.setOnClickListener(v -> onPhotoTap(position));
                addView(fullscreenButton, LayoutHelper.createFrame(36, 36, Gravity.BOTTOM | Gravity.RIGHT, 0, 0, 54, 10));

                final GestureDetector detector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDown(MotionEvent e) {
                        return true;
                    }

                    @Override
                    public boolean onSingleTapConfirmed(MotionEvent e) {
                        if (isPlayable()) {
                            // videos: tap plays, tap again toggles the sound; the corner button goes full screen
                            if (inlinePlayer != null && inlinePlayer.isPlaying(message)) {
                                toggleMute();
                            } else {
                                startPlayback();
                            }
                        } else {
                            onPhotoTap(position);
                        }
                        return true;
                    }

                    @Override
                    public void onLongPress(MotionEvent e) {
                        onPhotoLongPress(e.getRawX(), e.getRawY());
                    }

                    @Override
                    public boolean onDoubleTap(MotionEvent e) {
                        onPhotoDoubleTap();
                        return true;
                    }
                });
                setOnTouchListener((v, event) -> detector.onTouchEvent(event));
            }

            private ImageView makeControl(Context context, int icon) {
                final ImageView view = new ImageView(context);
                view.setScaleType(ImageView.ScaleType.CENTER);
                view.setImageResource(icon);
                view.setColorFilter(new PorterDuffColorFilter(0xFFFFFFFF, PorterDuff.Mode.SRC_IN));
                view.setBackground(Theme.createRoundRectDrawable(dp(18), 0x99111827));
                view.setVisibility(GONE);
                return view;
            }

            boolean isPlayable() {
                return message != null && (message.isVideo() || message.isGif()) && !message.isRoundVideo() && message.getDocument() != null;
            }

            void bind(MessageObject message, int position) {
                if (this.message != message && inlinePlayer != null && inlinePlayer.isPlaying(this.message)) {
                    inlinePlayer.stop();
                }
                this.message = message;
                this.position = position;
                final TLRPC.PhotoSize size = FileLoader.getClosestPhotoSizeWithSize(message.photoThumbs, AndroidUtilities.getPhotoSize());
                if (size != null) {
                    imageView.setImage(ImageLocation.getForObject(size, message.photoThumbsObject), "800_800", (Drawable) null, message.photoThumbsObject);
                } else {
                    // a video sent without a thumbnail: a dark frame with the play mark until it plays
                    imageView.setImageDrawable(new android.graphics.drawable.ColorDrawable(0xFF101010));
                }
                setContentDescription(LocaleController.getString(message.isVideo() ? R.string.AttachVideo : message.isGif() ? R.string.AttachGif : R.string.AttachPhoto));
                updateControls();
            }

            void startPlayback() {
                if (inlinePlayer == null || !isPlayable()) {
                    return;
                }
                if (inlinePlayer.play(this, message, (msg, rendering, failed) -> {
                    if (msg == message) {
                        updateControls();
                    }
                })) {
                    updateControls();
                }
            }

            private void toggleMute() {
                if (inlinePlayer == null || message == null || message.isGif()) {
                    return;
                }
                inlinePlayer.setMuted(!inlinePlayer.isMuted());
                updateControls();
                flashSound();
            }

            /** A short speaker mark in the middle when the sound changes (Instagram's tap feedback). */
            void flashSound() {
                if (inlinePlayer == null) {
                    return;
                }
                if (soundFlash == null) {
                    soundFlash = new ImageView(getContext());
                    soundFlash.setScaleType(ImageView.ScaleType.CENTER);
                    soundFlash.setColorFilter(new PorterDuffColorFilter(0xFFFFFFFF, PorterDuff.Mode.SRC_IN));
                    soundFlash.setBackground(Theme.createRoundRectDrawable(dp(32), 0x80111827));
                    soundFlash.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                    addView(soundFlash, LayoutHelper.createFrame(64, 64, Gravity.CENTER));
                }
                soundFlash.setImageResource(inlinePlayer.isMuted() ? R.drawable.media_unmute : R.drawable.media_mute);
                soundFlash.animate().cancel();
                soundFlash.setAlpha(0f);
                soundFlash.setScaleX(0.8f);
                soundFlash.setScaleY(0.8f);
                soundFlash.setVisibility(VISIBLE);
                soundFlash.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(140).withEndAction(() ->
                    soundFlash.animate().alpha(0f).setStartDelay(500).setDuration(220).withEndAction(() -> soundFlash.setVisibility(GONE)).start()).start();
            }

            void updateControls() {
                final boolean playable = isPlayable();
                final boolean playing = playable && inlinePlayer != null && inlinePlayer.isPlaying(message);
                playView.setVisibility(playable && !playing ? VISIBLE : GONE);
                fullscreenButton.setVisibility(playable ? VISIBLE : GONE);
                // films and clips say how long they are (and how big, past ten minutes) until they play
                final int seconds = playable && !message.isGif() ? (int) message.getDuration() : 0;
                if (seconds > 0 && !playing) {
                    final long bytes = message.getDocument() != null ? message.getDocument().size : 0;
                    durationView.setText(AndroidUtilities.formatShortDuration(seconds) + (seconds >= 600 && bytes > 0 ? " · " + AndroidUtilities.formatFileSize(bytes) : ""));
                    durationView.setVisibility(VISIBLE);
                } else {
                    durationView.setVisibility(GONE);
                }
                // GIFs have no sound
                final boolean showMute = playing && !message.isGif();
                muteButton.setVisibility(showMute ? VISIBLE : GONE);
                if (showMute) {
                    final boolean muted = inlinePlayer.isMuted();
                    // the icon shows the state, like Instagram: crossed speaker while muted
                    muteButton.setImageResource(muted ? R.drawable.media_unmute : R.drawable.media_mute);
                    muteButton.setContentDescription(LocaleController.getString(muted ? R.string.TigiUnmute : R.string.TigiMute));
                }
            }

            @Override
            protected void onDetachedFromWindow() {
                super.onDetachedFromWindow();
                // recycled or the screen went away: never leave a player running behind a card that is gone
                if (inlinePlayer != null && inlinePlayer.isPlaying(message)) {
                    inlinePlayer.stop();
                }
            }
        }
    }

    /* page dots */

    private static class DotsView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int count;
        private int selected;

        DotsView(Context context) {
            super(context);
        }

        void set(int count, int selected) {
            this.count = count;
            this.selected = selected;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (count < 2) {
                return;
            }
            final float dot = dp(6);
            final float wide = dp(18);
            final float gap = dp(6);
            final float total = (count - 1) * (dot + gap) + wide;
            float x = (getWidth() - total) / 2f;
            final float cy = getHeight() / 2f;
            for (int i = 0; i < count; i++) {
                final boolean active = i == selected;
                paint.setColor(active ? Theme.getColor(Theme.key_windowBackgroundWhiteBlueText) : Theme.multAlpha(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText), 0.4f));
                final float w = active ? wide : dot;
                canvas.drawRoundRect(x, cy - dot / 2f, x + w, cy + dot / 2f, dot / 2f, dot / 2f, paint);
                x += w + gap;
            }
        }
    }
}
