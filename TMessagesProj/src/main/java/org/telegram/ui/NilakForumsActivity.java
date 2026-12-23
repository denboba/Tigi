package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.Forum.ForumUtilities;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RadialProgressView;

import java.util.ArrayList;

/**
 * The Communities tab, laid out like Discord: on the left every Telegram group with topics (forum) the person is in,
 * on the right the selected one's topics, each opening its own chat. With "+", or when the person is in no forum yet,
 * the right side finds public forums to join. Everything comes from Telegram; Nilak keeps only which one was open.
 */
public class NilakForumsActivity extends BaseFragment implements NotificationCenter.NotificationCenterDelegate, MainTabsActivity.TabFragmentDelegate {

    private static final String KEY_SELECTED = "nilak_forum_selected";
    private static final int RAIL_WIDTH = 76;
    private static final int RAIL_ICON = 50;
    private static final int RAIL_ITEM_HEIGHT = 62;
    private static final int TOPIC_ICON = 36;
    private static final int MAX_RESULTS = 30;
    private static final long SEARCH_DELAY_MS = 600;
    private static final int MIN_QUERY_LENGTH = 3;
    /** Interests offered as chips under the search, after "For you" */
    private static final int[] INTERESTS = {
        R.string.NilakInterestLearning, R.string.NilakInterestTech, R.string.NilakInterestFootball, R.string.NilakInterestBusiness,
        R.string.NilakInterestFaith, R.string.NilakInterestGaming, R.string.NilakInterestMusic, R.string.NilakInterestLanguages
    };

    private boolean hasMainTabs;
    private final ArrayList<TLRPC.Chat> forums = new ArrayList<>();
    /** The open forum's chat id; 0 while finding communities */
    private long selectedId;

    private LinearLayout rail;
    private View railScroll;
    private ScrollView forumScroll;
    private LinearLayout forumColumn;
    private ScrollView discoverScroll;
    private LinearLayout discoverColumn;
    private LinearLayout results;
    private TextView headerMeta;
    private TextView newTopicButton;
    private EditText searchField;
    private LinearLayout chips;
    private int chip;
    private int searchGeneration;

    private final Runnable delayedSearch = () -> {
        if (searchField != null) {
            searchFor(searchField.getText().toString().trim());
        }
    };

    public NilakForumsActivity(Bundle args) {
        super(args);
    }

    @Override
    public boolean onFragmentCreate() {
        hasMainTabs = arguments != null && arguments.getBoolean("hasMainTabs", false);
        selectedId = MessagesController.getMainSettings(currentAccount).getLong(KEY_SELECTED, 0);
        getNotificationCenter().addObserver(this, NotificationCenter.dialogsNeedReload);
        getNotificationCenter().addObserver(this, NotificationCenter.topicsDidLoaded);
        getNotificationCenter().addObserver(this, NotificationCenter.chatInfoDidLoad);
        return super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        getNotificationCenter().removeObserver(this, NotificationCenter.dialogsNeedReload);
        getNotificationCenter().removeObserver(this, NotificationCenter.topicsDidLoaded);
        getNotificationCenter().removeObserver(this, NotificationCenter.chatInfoDidLoad);
        AndroidUtilities.cancelRunOnUIThread(delayedSearch);
        super.onFragmentDestroy();
    }

    @Override
    public void onResume() {
        super.onResume();
        bind();
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (fragmentView == null) {
            return;
        }
        if (id == NotificationCenter.dialogsNeedReload) {
            final int before = forums.size();
            bindRail();
            if (before == 0 && !forums.isEmpty() || selectedId != 0 && indexOf(selectedId) < 0) {
                bind();
            }
        } else if (id == NotificationCenter.topicsDidLoaded) {
            final long chatId = (Long) args[0];
            bindRail();
            if (chatId == selectedId) {
                showForum();
            }
        } else if (id == NotificationCenter.chatInfoDidLoad) {
            final TLRPC.ChatFull info = (TLRPC.ChatFull) args[0];
            if (info != null && info.id == selectedId && headerMeta != null) {
                headerMeta.setText(headerLine(getMessagesController().getChat(selectedId), info));
            }
        }
    }

    @Override
    public View createView(Context context) {
        actionBar.setAddToContainer(false);
        final FrameLayout root = new FrameLayout(context);
        if (TigiLilac.on()) {
            root.setBackground(TigiLilac.page());
        } else {
            root.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));
        }
        final LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.HORIZONTAL);
        content.setPadding(0, AndroidUtilities.statusBarHeight, 0, 0);
        ViewCompat.setOnApplyWindowInsetsListener(content, (v, insets) -> {
            final Insets bars = insets.getInsets(WindowInsetsCompat.Type.statusBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(0, Math.max(bars.top, 0), 0, 0);
            return insets;
        });

        final ScrollView railScrollView = new ScrollView(context);
        railScrollView.setVerticalScrollBarEnabled(false);
        railScrollView.setBackgroundColor(Theme.multAlpha(TigiLilac.on() ? 0xFFFFFFFF : Theme.getColor(Theme.key_windowBackgroundWhite), Theme.isCurrentThemeDark() ? 0.04f : 0.45f));
        rail = new LinearLayout(context);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setPadding(0, dp(12), 0, bottomSpace());
        railScrollView.addView(rail);
        railScroll = railScrollView;
        content.addView(railScrollView, LayoutHelper.createLinear(RAIL_WIDTH, LayoutHelper.MATCH_PARENT));

        final FrameLayout pane = new FrameLayout(context);
        forumScroll = new ScrollView(context);
        forumScroll.setVerticalScrollBarEnabled(false);
        forumColumn = new LinearLayout(context);
        forumColumn.setOrientation(LinearLayout.VERTICAL);
        forumColumn.setPadding(dp(12), 0, dp(12), bottomSpace() + dp(72));
        forumScroll.addView(forumColumn);
        pane.addView(forumScroll, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        discoverScroll = new ScrollView(context);
        discoverScroll.setVerticalScrollBarEnabled(false);
        discoverColumn = new LinearLayout(context);
        discoverColumn.setOrientation(LinearLayout.VERTICAL);
        discoverColumn.setPadding(0, 0, 0, bottomSpace() + dp(16));
        discoverScroll.addView(discoverColumn);
        pane.addView(discoverScroll, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        createDiscover(context);

        newTopicButton = new TextView(context);
        newTopicButton.setText("+  " + LocaleController.getString(R.string.NilakForumsNewTopic));
        newTopicButton.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        newTopicButton.setTypeface(TigiStyle.displayBold());
        newTopicButton.setTextColor(0xFFFFFFFF);
        newTopicButton.setGravity(Gravity.CENTER);
        newTopicButton.setPadding(dp(18), 0, dp(18), 0);
        newTopicButton.setBackground(TigiStyle.primaryPill(24));
        newTopicButton.setElevation(dp(4));
        newTopicButton.setOnClickListener(v -> {
            if (selectedId != 0) {
                presentFragment(TopicCreateFragment.create(selectedId, 0));
            }
        });
        pane.addView(newTopicButton, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, 48, Gravity.BOTTOM | (LocaleController.isRTL ? Gravity.LEFT : Gravity.RIGHT), 16, 0, 16, 0));
        ((FrameLayout.LayoutParams) newTopicButton.getLayoutParams()).bottomMargin = bottomSpace() + dp(14);

        content.addView(pane, LayoutHelper.createLinear(0, LayoutHelper.MATCH_PARENT, 1f));
        root.addView(content, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        fragmentView = root;
        bind();
        return fragmentView;
    }

    private int bottomSpace() {
        return hasMainTabs ? TigiNavigation.tabsBottomSpace() : AndroidUtilities.navigationBarHeight + dp(8);
    }

    /* the rail */

    private void bind() {
        if (fragmentView == null) {
            return;
        }
        final long before = selectedId;
        bindRail();
        if (selectedId != 0 && indexOf(selectedId) < 0) {
            selectedId = forums.isEmpty() ? 0 : forums.get(0).id;
        } else if (selectedId == 0 && !forums.isEmpty() && !isDiscovering) {
            selectedId = forums.get(0).id;
        }
        if (selectedId != before) {
            bindRail();
        }
        if (selectedId == 0) {
            showDiscover();
        } else {
            showForum();
        }
    }

    /** "+" was tapped: finding stays open even though the person has forums */
    private boolean isDiscovering;

    private int indexOf(long chatId) {
        for (int i = 0; i < forums.size(); i++) {
            if (forums.get(i).id == chatId) {
                return i;
            }
        }
        return -1;
    }

    private void bindRail() {
        if (rail == null) {
            return;
        }
        forums.clear();
        forums.addAll(NilakForums.joined(currentAccount));
        // A community joined a moment ago stays open until Telegram adds it to the chats list
        final TLRPC.Chat selected = selectedId != 0 && indexOf(selectedId) < 0 ? getMessagesController().getChat(selectedId) : null;
        if (NilakForums.isForum(selected) && !ChatObject.isNotInChat(selected)) {
            forums.add(0, selected);
        }
        railScroll.setVisibility(forums.isEmpty() ? View.GONE : View.VISIBLE);
        rail.removeAllViews();
        final Context context = getParentActivity();
        if (context == null) {
            return;
        }
        for (TLRPC.Chat forum : forums) {
            if (getMessagesController().getTopicsController().getTopics(forum.id) == null) {
                getMessagesController().getTopicsController().loadTopics(forum.id);
            }
            rail.addView(railItem(context, forum), LayoutHelper.createLinear(RAIL_WIDTH, RAIL_ITEM_HEIGHT));
        }
        final View separator = new View(context);
        separator.setBackground(Theme.createRoundRectDrawable(dp(1), Theme.multAlpha(TigiStyle.accent(), 0.18f)));
        rail.addView(separator, LayoutHelper.createLinear(28, 2, Gravity.CENTER_HORIZONTAL, 0, 6, 0, 10));
        final TextView add = new TextView(context);
        add.setText("+");
        add.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 26);
        add.setTypeface(TigiStyle.displayBold());
        add.setTextColor(TigiStyle.accent());
        add.setGravity(Gravity.CENTER);
        final android.graphics.drawable.GradientDrawable dashed = new android.graphics.drawable.GradientDrawable();
        dashed.setCornerRadius(dp(NilakForums.AVATAR_RADIUS * RAIL_ICON / 54f));
        dashed.setColor(isDiscovering || selectedId == 0 ? Theme.multAlpha(TigiStyle.accent(), 0.14f) : TigiLilac.on() ? TigiLilac.card() : Theme.getColor(Theme.key_windowBackgroundWhite));
        dashed.setStroke(Math.max(1, dp(1.5f)), Theme.multAlpha(TigiStyle.accent(), 0.45f), dp(4), dp(3));
        add.setBackground(dashed);
        add.setContentDescription(LocaleController.getString(R.string.NilakForumsFindTitle));
        add.setOnClickListener(v -> {
            isDiscovering = true;
            selectedId = 0;
            bindRail();
            showDiscover();
        });
        rail.addView(add, LayoutHelper.createLinear(RAIL_ICON, RAIL_ICON, Gravity.CENTER_HORIZONTAL));
    }

    private View railItem(Context context, TLRPC.Chat forum) {
        final boolean isSelected = forum.id == selectedId;
        final FrameLayout item = new FrameLayout(context);
        final View indicator = new View(context);
        indicator.setBackground(Theme.createRoundRectDrawable(dp(3), TigiStyle.accent()));
        indicator.setVisibility(isSelected ? View.VISIBLE : View.INVISIBLE);
        item.addView(indicator, LayoutHelper.createFrame(4, 32, (LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT) | Gravity.CENTER_VERTICAL));
        final FrameLayout ring = new FrameLayout(context);
        if (isSelected) {
            final android.graphics.drawable.GradientDrawable stroke = new android.graphics.drawable.GradientDrawable();
            stroke.setCornerRadius(dp(NilakForums.AVATAR_RADIUS * (RAIL_ICON + 6) / 54f));
            stroke.setStroke(dp(2.5f), TigiStyle.accent());
            ring.setBackground(stroke);
        }
        final BackupImageView avatar = NilakForums.avatar(context, currentAccount, forum, RAIL_ICON);
        ring.addView(avatar, LayoutHelper.createFrame(RAIL_ICON, RAIL_ICON, Gravity.CENTER));
        item.addView(ring, LayoutHelper.createFrame(RAIL_ICON + 8, RAIL_ICON + 8, Gravity.CENTER));
        final int unread = unreadOf(forum);
        if (unread > 0) {
            final TextView badge = new TextView(context);
            badge.setText(unread > 99 ? "99+" : String.valueOf(unread));
            badge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
            badge.setTypeface(TigiStyle.displayBold());
            badge.setTextColor(0xFFFFFFFF);
            badge.setGravity(Gravity.CENTER);
            badge.setMinWidth(dp(18));
            badge.setPadding(dp(4), 0, dp(4), 0);
            final android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
            shape.setCornerRadius(dp(9));
            shape.setColor(0xFFE5484D);
            shape.setStroke(dp(2), TigiLilac.on() ? 0xFFF3EDFB : Theme.getColor(Theme.key_windowBackgroundGray));
            badge.setBackground(shape);
            item.addView(badge, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, 18, Gravity.BOTTOM | Gravity.RIGHT, 0, 0, 8, 4));
        }
        item.setContentDescription(forum.title + (unread > 0 ? ", " + LocaleController.formatPluralString("NewMessages", unread) : ""));
        item.setOnClickListener(v -> select(forum.id));
        item.setOnLongClickListener(v -> TigiNavigation.openChatInfo(this, forum.id));
        return item;
    }

    /** Unread messages in the topics that are not muted; the chat's own count until its topics are loaded */
    private int unreadOf(TLRPC.Chat forum) {
        if (getMessagesController().getTopicsController().getTopics(forum.id) != null) {
            return getMessagesController().getTopicsController().getForumUnreadCount(forum.id)[3];
        }
        final TLRPC.Dialog dialog = getMessagesController().dialogs_dict.get(-forum.id);
        return dialog != null ? dialog.unread_count : 0;
    }

    private void select(long chatId) {
        isDiscovering = false;
        selectedId = chatId;
        MessagesController.getMainSettings(currentAccount).edit().putLong(KEY_SELECTED, chatId).apply();
        bindRail();
        showForum();
        forumScroll.scrollTo(0, 0);
    }

    /* one forum: its header and topics */

    private void showForum() {
        final TLRPC.Chat chat = getMessagesController().getChat(selectedId);
        if (chat == null || getParentActivity() == null) {
            return;
        }
        discoverScroll.setVisibility(View.GONE);
        forumScroll.setVisibility(View.VISIBLE);
        newTopicButton.setVisibility(ChatObject.canCreateTopic(chat) ? View.VISIBLE : View.GONE);
        final Context context = getParentActivity();
        forumColumn.removeAllViews();
        forumColumn.addView(topBar(context), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 52));
        forumColumn.addView(forumHeader(context, chat), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 4, 0, 0));

        final TextView label = new TextView(context);
        label.setText(LocaleController.getString(R.string.NilakForumsTopics).toUpperCase());
        label.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        label.setTypeface(TigiStyle.displayBold());
        label.setLetterSpacing(0.06f);
        label.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        forumColumn.addView(label, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 10, 16, 10, 6));

        final LinearLayout list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setBackground(Theme.createRoundRectDrawable(dp(20), surface()));
        final ArrayList<TLRPC.TL_forumTopic> topics = getMessagesController().getTopicsController().getTopics(chat.id);
        if (topics == null) {
            getMessagesController().getTopicsController().loadTopics(chat.id);
            final RadialProgressView spinner = new RadialProgressView(context);
            spinner.setProgressColor(TigiStyle.accent());
            list.addView(spinner, LayoutHelper.createLinear(36, 36, Gravity.CENTER, 0, 20, 0, 20));
        } else {
            int shown = 0;
            for (TLRPC.TL_forumTopic topic : topics) {
                if (topic.hidden) {
                    continue;
                }
                if (shown > 0) {
                    final View line = new View(context);
                    line.setBackgroundColor(Theme.multAlpha(TigiStyle.accent(), 0.07f));
                    list.addView(line, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1, 59, 0, 0, 0));
                }
                list.addView(topicRow(context, chat, topic), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
                shown++;
            }
            if (shown == 0) {
                final TextView empty = new TextView(context);
                empty.setText(LocaleController.getString(R.string.NilakForumsNoTopics));
                empty.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
                empty.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(dp(16), dp(24), dp(16), dp(24));
                list.addView(empty);
            }
        }
        forumColumn.addView(list, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
    }

    private int surface() {
        return TigiLilac.on() ? TigiLilac.card() : Theme.getColor(Theme.key_windowBackgroundWhite);
    }

    private View topBar(Context context) {
        final LinearLayout bar = new LinearLayout(context);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        final TextView title = new TextView(context);
        title.setText(LocaleController.getString(R.string.NilakCommunities));
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 21);
        title.setTypeface(TigiStyle.displayExtraBold());
        title.setTextColor(TigiLilac.on() ? TigiLilac.ink() : Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        bar.addView(title, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 2, 0, 0, 0));
        final ImageView search = new ImageView(context);
        search.setImageResource(R.drawable.msg_search);
        search.setScaleType(ImageView.ScaleType.CENTER);
        search.setColorFilter(new android.graphics.PorterDuffColorFilter(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText), android.graphics.PorterDuff.Mode.SRC_IN));
        search.setBackground(Theme.createCircleDrawable(dp(36), surface()));
        search.setContentDescription(LocaleController.getString(R.string.NilakForumsSearch));
        search.setOnClickListener(v -> {
            isDiscovering = true;
            selectedId = 0;
            bindRail();
            showDiscover();
            searchField.requestFocus();
            AndroidUtilities.showKeyboard(searchField);
        });
        bar.addView(search, LayoutHelper.createLinear(36, 36));
        return bar;
    }

    private View forumHeader(Context context, TLRPC.Chat chat) {
        final LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Theme.createRoundRectDrawable(dp(22), surface()));
        card.setClipToOutline(true);
        card.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(22));
            }
        });
        final View banner = new View(context);
        banner.setBackground(new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
            new int[]{0xFF6A3FD0, 0xFFA77CF0, 0xFFF3A6C8}));
        card.addView(banner, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 72));

        final FrameLayout body = new FrameLayout(context);
        final LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(14), dp(36), dp(14), dp(12));
        final TextView name = new TextView(context);
        name.setText(chat.title);
        name.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17);
        name.setTypeface(TigiStyle.displayExtraBold());
        name.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(name);
        headerMeta = new TextView(context);
        headerMeta.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        headerMeta.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        final TLRPC.ChatFull full = getMessagesController().getChatFull(chat.id);
        if (full == null) {
            getMessagesController().loadFullChat(chat.id, classGuid, true);
        }
        headerMeta.setText(headerLine(chat, full));
        texts.addView(headerMeta, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));
        body.addView(texts, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        final FrameLayout avatarFrame = new FrameLayout(context);
        avatarFrame.setBackground(Theme.createRoundRectDrawable(dp(NilakForums.AVATAR_RADIUS * 64 / 54f), surface()));
        avatarFrame.setPadding(dp(3), dp(3), dp(3), dp(3));
        avatarFrame.addView(NilakForums.avatar(context, currentAccount, chat, 58), LayoutHelper.createFrame(58, 58));
        final FrameLayout.LayoutParams avatarParams = LayoutHelper.createFrame(64, 64, Gravity.TOP | (LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT), 11, 0, 11, 0);
        avatarParams.topMargin = -dp(32);
        body.addView(avatarFrame, avatarParams);
        body.setClipChildren(false);

        final ImageView more = new ImageView(context);
        more.setImageResource(R.drawable.ic_ab_other);
        more.setScaleType(ImageView.ScaleType.CENTER);
        more.setColorFilter(new android.graphics.PorterDuffColorFilter(TigiStyle.accent(), android.graphics.PorterDuff.Mode.SRC_IN));
        more.setBackground(Theme.createCircleDrawable(dp(34), Theme.multAlpha(TigiStyle.accent(), 0.10f)));
        more.setContentDescription(LocaleController.getString(R.string.AccDescrMoreOptions));
        more.setOnClickListener(v -> TigiNavigation.openChatInfo(this, chat.id));
        body.addView(more, LayoutHelper.createFrame(34, 34, Gravity.TOP | (LocaleController.isRTL ? Gravity.LEFT : Gravity.RIGHT), 12, 10, 12, 0));
        card.setClipChildren(false);
        card.addView(body, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        card.setOnClickListener(v -> TigiNavigation.openChatInfo(this, chat.id));
        return card;
    }

    /** "826 members · 41 online" */
    private static String headerLine(TLRPC.Chat chat, TLRPC.ChatFull full) {
        if (chat == null) {
            return "";
        }
        final int members = full != null && full.participants_count > 0 ? full.participants_count : chat.participants_count;
        final StringBuilder out = new StringBuilder();
        if (members > 0) {
            out.append(LocaleController.formatPluralStringComma("Members", members));
        }
        if (full != null && full.online_count > 1) {
            out.append(out.length() > 0 ? " · " : "").append(LocaleController.formatString(R.string.NilakForumsOnline, LocaleController.formatShortNumber(full.online_count, null)));
        }
        return out.toString();
    }

    private View topicRow(Context context, TLRPC.Chat chat, TLRPC.TL_forumTopic topic) {
        final int ink = Theme.getColor(Theme.key_windowBackgroundWhiteBlackText);
        final int gray = Theme.getColor(Theme.key_windowBackgroundWhiteGrayText);
        final LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        row.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), Theme.RIPPLE_MASK_ALL));

        final FrameLayout iconBox = new FrameLayout(context);
        final int tint = topic.id == 1 || topic.icon_color == 0 ? TigiStyle.accent() : topic.icon_color | 0xFF000000;
        iconBox.setBackground(Theme.createRoundRectDrawable(dp(12), Theme.multAlpha(tint, 0.13f)));
        final BackupImageView icon = new BackupImageView(context);
        ForumUtilities.setTopicIcon(icon, topic);
        iconBox.addView(icon, LayoutHelper.createFrame(24, 24, Gravity.CENTER));
        row.addView(iconBox, LayoutHelper.createLinear(TOPIC_ICON, TOPIC_ICON));

        final LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        final TextView title = new TextView(context);
        final android.text.SpannableStringBuilder name = new android.text.SpannableStringBuilder("# ");
        name.setSpan(new android.text.style.ForegroundColorSpan(Theme.multAlpha(TigiStyle.accent(), 0.55f)), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        name.append(topic.title);
        title.setText(name);
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        title.setTypeface(TigiStyle.displayBold());
        title.setTextColor(topic.unread_count > 0 ? ink : Theme.multAlpha(ink, 0.75f));
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(title);
        final CharSequence preview = preview(topic);
        if (preview != null) {
            final TextView last = new TextView(context);
            last.setText(preview);
            last.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
            last.setTextColor(gray);
            last.setSingleLine(true);
            last.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(last, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 1, 0, 0));
        }
        row.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 11, 0, 8, 0));

        final LinearLayout side = new LinearLayout(context);
        side.setOrientation(LinearLayout.VERTICAL);
        side.setGravity(Gravity.END);
        final TextView when = new TextView(context);
        when.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        when.setTextColor(gray);
        if (topic.pinned) {
            when.setText(LocaleController.getString(R.string.NilakForumsPinned));
        } else if (topic.topMessage != null) {
            when.setText(LocaleController.stringForMessageListDate(topic.topMessage.date));
        }
        side.addView(when, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.END));
        if (topic.unread_count > 0) {
            final TextView badge = new TextView(context);
            badge.setText(topic.unread_count > 999 ? "999+" : String.valueOf(topic.unread_count));
            badge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
            badge.setTypeface(TigiStyle.displayBold());
            badge.setTextColor(0xFFFFFFFF);
            badge.setGravity(Gravity.CENTER);
            badge.setMinWidth(dp(20));
            badge.setPadding(dp(6), 0, dp(6), 0);
            final boolean isMuted = getMessagesController().isDialogMuted(-chat.id, topic.id);
            badge.setBackground(Theme.createRoundRectDrawable(dp(10), isMuted ? Theme.multAlpha(gray, 0.55f) : TigiStyle.accent()));
            side.addView(badge, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 20, Gravity.END, 0, 4, 0, 0));
        }
        row.addView(side, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        row.setOnClickListener(v -> ForumUtilities.openTopic(this, chat.id, topic, 0));
        return row;
    }

    /** "Chala: Who is joining the call tonight?" from the topic's newest message */
    private CharSequence preview(TLRPC.TL_forumTopic topic) {
        if (topic.topMessage == null) {
            return null;
        }
        final MessageObject message = new MessageObject(currentAccount, topic.topMessage, false, false);
        final CharSequence text = message.messageText != null ? message.messageText.toString().replace('\n', ' ') : "";
        String sender = null;
        final long fromId = message.getFromChatId();
        if (fromId > 0) {
            final TLRPC.User user = getMessagesController().getUser(fromId);
            sender = user != null ? (user.self ? LocaleController.getString(R.string.FromYou) : UserObject.getFirstName(user)) : null;
        } else if (fromId < 0) {
            final TLRPC.Chat from = getMessagesController().getChat(-fromId);
            sender = from != null ? from.title : null;
        }
        if (TextUtils.isEmpty(sender)) {
            return text;
        }
        final android.text.SpannableStringBuilder out = new android.text.SpannableStringBuilder(sender + ": ");
        out.setSpan(new android.text.style.ForegroundColorSpan(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText)), 0, out.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        out.append(text);
        return out;
    }

    /* finding communities */

    private void createDiscover(Context context) {
        final TextView title = new TextView(context);
        title.setText(LocaleController.getString(R.string.NilakForumsFindTitle));
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 25);
        title.setTypeface(TigiStyle.displayExtraBold());
        title.setTextColor(TigiLilac.on() ? TigiLilac.ink() : Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        discoverColumn.addView(title, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 16, 14, 16, 0));
        final TextView text = new TextView(context);
        text.setText(LocaleController.getString(R.string.NilakForumsFindText));
        text.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        text.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        text.setLineSpacing(dp(2), 1f);
        discoverColumn.addView(text, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 16, 6, 16, 0));

        searchField = new EditText(context);
        searchField.setHint(LocaleController.getString(R.string.NilakForumsSearch));
        searchField.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        searchField.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        searchField.setHintTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        searchField.setSingleLine(true);
        searchField.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchField.setPadding(dp(18), 0, dp(18), 0);
        searchField.setBackground(Theme.createRoundRectDrawable(dp(22), surface()));
        searchField.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                AndroidUtilities.cancelRunOnUIThread(delayedSearch);
                if (s.toString().trim().length() >= MIN_QUERY_LENGTH) {
                    AndroidUtilities.runOnUIThread(delayedSearch, SEARCH_DELAY_MS);
                } else if (s.length() == 0) {
                    searchChip(chip);
                }
            }
        });
        searchField.setOnEditorActionListener((v, actionId, event) -> {
            AndroidUtilities.cancelRunOnUIThread(delayedSearch);
            searchFor(searchField.getText().toString().trim());
            AndroidUtilities.hideKeyboard(searchField);
            return true;
        });
        discoverColumn.addView(searchField, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 44, 16, 14, 16, 0));

        final HorizontalScrollView chipScroll = new HorizontalScrollView(context);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chips = new LinearLayout(context);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setPadding(dp(16), 0, dp(8), 0);
        for (int i = 0; i <= INTERESTS.length; i++) {
            final int index = i;
            final TextView view = new TextView(context);
            view.setText(i == 0 ? LocaleController.getString(R.string.NilakForumsForYou) : LocaleController.getString(INTERESTS[i - 1]));
            view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            view.setTypeface(TigiStyle.displayBold());
            view.setGravity(Gravity.CENTER);
            view.setPadding(dp(13), 0, dp(13), 0);
            view.setOnClickListener(v -> {
                searchField.setText("");
                searchChip(index);
            });
            chips.addView(view, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 34, 0, 0, 8, 0));
        }
        chipScroll.addView(chips);
        discoverColumn.addView(chipScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 12, 0, 0));

        results = new LinearLayout(context);
        results.setOrientation(LinearLayout.VERTICAL);
        discoverColumn.addView(results, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 16, 14, 16, 0));
    }

    private void showDiscover() {
        forumScroll.setVisibility(View.GONE);
        newTopicButton.setVisibility(View.GONE);
        discoverScroll.setVisibility(View.VISIBLE);
        if (results.getChildCount() == 0) {
            searchChip(chip);
        }
    }

    private void bindChips() {
        for (int i = 0; i < chips.getChildCount(); i++) {
            final TextView view = (TextView) chips.getChildAt(i);
            final boolean isOn = i == chip && searchField.length() == 0;
            view.setTextColor(isOn ? 0xFFFFFFFF : Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
            view.setBackground(isOn ? TigiStyle.primaryPill(17) : Theme.createRoundRectDrawable(dp(17), surface()));
        }
    }

    private void searchChip(int index) {
        chip = index;
        bindChips();
        final ArrayList<String> queries;
        if (index == 0) {
            queries = NilakForums.forYouQueries(null);
        } else {
            queries = new ArrayList<>();
            queries.add(LocaleController.getString(INTERESTS[index - 1]));
        }
        search(queries);
    }

    private void searchFor(String query) {
        if (TextUtils.isEmpty(query)) {
            return;
        }
        bindChips();
        final ArrayList<String> queries = new ArrayList<>();
        queries.add(query);
        search(queries);
    }

    private void search(ArrayList<String> queries) {
        final int generation = ++searchGeneration;
        results.removeAllViews();
        final RadialProgressView spinner = new RadialProgressView(getParentActivity());
        spinner.setProgressColor(TigiStyle.accent());
        results.addView(spinner, LayoutHelper.createLinear(40, 40, Gravity.CENTER, 0, 32, 0, 0));
        NilakForums.search(currentAccount, queries, found -> {
            if (generation != searchGeneration || fragmentView == null || getParentActivity() == null) {
                return;
            }
            results.removeAllViews();
            if (found.isEmpty()) {
                final TextView empty = new TextView(getParentActivity());
                empty.setText(LocaleController.getString(R.string.NilakForumsNothing));
                empty.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
                empty.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
                empty.setGravity(Gravity.CENTER);
                results.addView(empty, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 32, 0, 0));
                return;
            }
            for (int i = 0; i < found.size() && i < MAX_RESULTS; i++) {
                final TLRPC.Chat chat = found.get(i);
                results.addView(NilakForums.card(this, chat, false, this::bindRail, () -> select(chat.id)),
                    LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));
            }
        });
    }

    /* the tab bar */

    @Override
    public void onParentScrollToTop() {
        if (forumScroll != null && forumScroll.getVisibility() == View.VISIBLE) {
            forumScroll.smoothScrollTo(0, 0);
        } else if (discoverScroll != null) {
            discoverScroll.smoothScrollTo(0, 0);
        }
    }

    @Override
    public boolean canParentTabsSlide(MotionEvent ev, boolean forward) {
        return true;
    }
}
