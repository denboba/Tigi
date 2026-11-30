package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.UserObject;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.Reactions.ChatCustomReactionsEditActivity;

/**
 * Nilak's Edit profile: who you are (photo, name, username, bio: Telegram's own editor) and how people see your posts
 * (visibility, comments, reactions, insights, followers, sharing the Following count). The personal channel behind
 * the posts is never named; its name, photo and description follow the profile (TigiIdentity).
 */
public class TigiEditProfileActivity extends BaseFragment implements NotificationCenter.NotificationCenterDelegate {

    private static final int AVATAR_SIZE = 92;
    private static final int CAMERA_BADGE_SIZE = 30;
    private static final int ROW_ICON_SIZE = 30;
    private static final int CARD_RADIUS = 18;

    private ScrollView scroll;
    private LinearLayout column;
    /** A channel setting tapped before the channel's details arrived: it opens once they do */
    private Utilities.Callback<TLRPC.ChatFull> pendingSetting;

    @Override
    public boolean onFragmentCreate() {
        getNotificationCenter().addObserver(this, NotificationCenter.chatInfoDidLoad);
        final TLRPC.Chat posts = TigiPosting.ownChannel(currentAccount);
        if (posts != null && getMessagesController().getChatFull(posts.id) == null) {
            getMessagesController().loadFullChat(posts.id, classGuid, true);
        }
        return super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        getNotificationCenter().removeObserver(this, NotificationCenter.chatInfoDidLoad);
        super.onFragmentDestroy();
        // Whatever changed here (name, photo, bio) shows on the posts' side too
        TigiIdentity.sync(currentAccount, true);
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id != NotificationCenter.chatInfoDidLoad || !(args[0] instanceof TLRPC.ChatFull)) {
            return;
        }
        final TLRPC.ChatFull full = (TLRPC.ChatFull) args[0];
        final TLRPC.Chat posts = TigiPosting.ownChannel(currentAccount);
        if (posts == null || full.id != posts.id) {
            return;
        }
        if (pendingSetting != null) {
            final Utilities.Callback<TLRPC.ChatFull> setting = pendingSetting;
            pendingSetting = null;
            setting.run(full);
        }
        if (column != null) {
            build();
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
        final LinearLayout page = new LinearLayout(context);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(0, AndroidUtilities.statusBarHeight, 0, 0);

        final LinearLayout bar = new LinearLayout(context);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        final ImageView back = new ImageView(context);
        back.setScaleType(ImageView.ScaleType.CENTER);
        back.setImageResource(R.drawable.ic_ab_back);
        back.setColorFilter(ink());
        back.setContentDescription(LocaleController.getString(R.string.AccDescrGoBack));
        back.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), Theme.RIPPLE_MASK_CIRCLE_20DP));
        back.setOnClickListener(v -> finishFragment());
        if (LocaleController.isRTL) {
            back.setScaleX(-1f);
        }
        bar.addView(back, LayoutHelper.createLinear(48, 56));
        final TextView title = new TextView(context);
        title.setText(LocaleController.getString(R.string.TigiProfileEdit));
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
        title.setTypeface(TigiStyle.displayExtraBold());
        title.setTextColor(ink());
        title.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        androidx.core.view.ViewCompat.setAccessibilityHeading(title, true);
        bar.addView(title, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 4, 0, 8, 0));
        page.addView(bar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 56));

        scroll = new ScrollView(context);
        column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(12), 0, dp(12), dp(28));
        scroll.addView(column);
        page.addView(scroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 0, 1f));
        root.addView(page, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        fragmentView = root;
        build();
        return fragmentView;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (column != null) {
            build();
        }
    }

    private int ink() {
        return TigiLilac.on() ? TigiLilac.ink() : Theme.getColor(Theme.key_windowBackgroundWhiteBlackText);
    }

    private int meta() {
        return TigiLilac.on() ? TigiLilac.meta() : Theme.getColor(Theme.key_windowBackgroundWhiteGrayText);
    }

    private int cardColor() {
        return TigiLilac.on() ? TigiLilac.card() : Theme.getColor(Theme.key_windowBackgroundWhite);
    }

    private void build() {
        final int scrollY = scroll != null ? scroll.getScrollY() : 0;
        column.removeAllViews();
        final Context context = getParentActivity();
        if (context == null) {
            return;
        }
        final TLRPC.User me = getUserConfig().getCurrentUser();
        final TLRPC.UserFull meFull = me != null ? getMessagesController().getUserFull(me.id) : null;
        final TLRPC.Chat posts = TigiPosting.ownChannel(currentAccount);
        final String username = me != null ? UserObject.getPublicUsername(me) : null;

        column.addView(identityHeader(context, me, username));

        section(context, R.string.NilakAboutYou);
        final LinearLayout about = card(context);
        field(context, about, R.string.NilakFieldName, me != null ? UserObject.getUserName(me) : "", true);
        field(context, about, R.string.NilakFieldUsername, TextUtils.isEmpty(username) ? LocaleController.getString(R.string.NilakFieldAdd) : "@" + username, true);
        field(context, about, R.string.NilakFieldBio, meFull != null && !TextUtils.isEmpty(meFull.about) ? meFull.about : LocaleController.getString(R.string.NilakFieldAdd), false);

        section(context, R.string.NilakYourPosts);
        final LinearLayout postsCard = card(context);
        if (posts == null) {
            // Nothing posted yet: the settings appear with the first post
            final TextView none = new TextView(context);
            none.setText(LocaleController.getString(R.string.NilakYourPostsLater));
            none.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            none.setTextColor(meta());
            none.setPadding(dp(16), dp(14), dp(16), dp(14));
            postsCard.addView(none);
        } else {
            final TLRPC.ChatFull full = getMessagesController().getChatFull(posts.id);
            final boolean isPublic = !TextUtils.isEmpty(org.telegram.messenger.ChatObject.getPublicUsername(posts));
            row(context, postsCard, R.drawable.msg_permissions, R.string.NilakWhoCanSee,
                LocaleController.getString(isPublic ? R.string.NilakEveryone : R.string.NilakInviteOnly), true,
                () -> withChannelInfo(posts, info -> {
                    final ChatEditTypeActivity fragment = new ChatEditTypeActivity(posts.id, false);
                    fragment.setInfo(info);
                    presentFragment(fragment);
                }));
            row(context, postsCard, R.drawable.msg_discussion, R.string.NilakComments,
                full != null ? LocaleController.getString(full.linked_chat_id != 0 ? R.string.NilakOn : R.string.NilakOff) : null, true,
                () -> withChannelInfo(posts, info -> {
                    // Telegram's discussion screen needs the channel's details before it opens
                    final ChatLinkActivity fragment = new ChatLinkActivity(posts.id);
                    fragment.setInfo(info);
                    presentFragment(fragment);
                }));
            row(context, postsCard, R.drawable.msg_reactions2, R.string.NilakReactions, null, true,
                () -> withChannelInfo(posts, info -> presentFragment(new ChatCustomReactionsEditActivity(posts.id, info))));
            row(context, postsCard, R.drawable.msg_stats, R.string.NilakInsights, null, true,
                () -> presentFragment(StatisticActivity.create(posts)));
            row(context, postsCard, R.drawable.msg_groups, R.string.TigiProfileFollowers,
                full != null ? LocaleController.formatShortNumber(Math.max(0, full.participants_count - 1), null) : null, true,
                () -> withChannelInfo(posts, info -> {
                    final Bundle args = new Bundle();
                    args.putLong("chat_id", posts.id);
                    args.putInt("type", ChatUsersActivity.TYPE_USERS);
                    final ChatUsersActivity fragment = new ChatUsersActivity(args);
                    fragment.setInfo(info);
                    presentFragment(fragment);
                }));
            row(context, postsCard, R.drawable.msg_settings, R.string.NilakAllChannelSettings, null, true,
                () -> withChannelInfo(posts, info -> {
                    // Telegram's own channel settings: name, description, type, discussion, admins, members, deletion
                    final Bundle args = new Bundle();
                    args.putLong("chat_id", posts.id);
                    final ChatEditActivity fragment = new ChatEditActivity(args);
                    fragment.setInfo(info);
                    presentFragment(fragment);
                }));
            toggle(context, postsCard, R.string.NilakShareFollowing, R.string.NilakShareFollowingInfo, TigiIdentity.sharesFollowing(currentAccount),
                value -> TigiIdentity.setSharesFollowing(currentAccount, value));
        }

        section(context, R.string.NilakAccount);
        final LinearLayout account = card(context);
        row(context, account, R.drawable.msg_secret, R.string.NilakPrivacy, null, false, () -> presentFragment(new PrivacySettingsActivity()));

        if (scroll != null && scrollY > 0) {
            scroll.post(() -> scroll.scrollTo(0, scrollY));
        }
    }

    /** Runs a channel setting with the channel's details, loading them first when they are not here yet */
    private void withChannelInfo(TLRPC.Chat posts, Utilities.Callback<TLRPC.ChatFull> setting) {
        final TLRPC.ChatFull full = getMessagesController().getChatFull(posts.id);
        if (full != null) {
            setting.run(full);
            return;
        }
        pendingSetting = setting;
        getMessagesController().loadFullChat(posts.id, classGuid, true);
        BulletinFactory.of(this).createSimpleBulletin(R.raw.info, LocaleController.getString(R.string.Loading)).show();
    }

    /** The photo with a camera mark, the name and @username, and one button to Telegram's profile editor */
    private View identityHeader(Context context, TLRPC.User me, String username) {
        final LinearLayout identity = new LinearLayout(context);
        identity.setOrientation(LinearLayout.VERTICAL);
        identity.setGravity(Gravity.CENTER_HORIZONTAL);
        identity.setPadding(0, dp(12), 0, dp(6));

        final FrameLayout photo = new FrameLayout(context);
        final BackupImageView avatar = new BackupImageView(context);
        avatar.setRoundRadius(dp(AVATAR_SIZE / 2f));
        if (me != null) {
            final AvatarDrawable drawable = new AvatarDrawable();
            drawable.setInfo(currentAccount, me);
            avatar.setForUserOrChat(me, drawable);
        }
        photo.addView(avatar, LayoutHelper.createFrame(AVATAR_SIZE, AVATAR_SIZE));
        final ImageView camera = new ImageView(context);
        camera.setScaleType(ImageView.ScaleType.CENTER);
        camera.setImageResource(R.drawable.msg_camera);
        camera.setColorFilter(new PorterDuffColorFilter(0xFFFFFFFF, PorterDuff.Mode.SRC_IN));
        final android.graphics.drawable.GradientDrawable badge = new android.graphics.drawable.GradientDrawable();
        badge.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        badge.setColor(TigiStyle.accent());
        badge.setStroke(dp(2), cardColor());
        camera.setBackground(badge);
        camera.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        photo.addView(camera, LayoutHelper.createFrame(CAMERA_BADGE_SIZE, CAMERA_BADGE_SIZE, Gravity.BOTTOM | (LocaleController.isRTL ? Gravity.LEFT : Gravity.RIGHT)));
        photo.setOnClickListener(v -> presentFragment(new UserInfoActivity()));
        identity.addView(photo, LayoutHelper.createLinear(AVATAR_SIZE, AVATAR_SIZE, Gravity.CENTER_HORIZONTAL));

        final TextView name = new TextView(context);
        name.setText(me != null ? UserObject.getUserName(me) : "");
        name.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
        name.setTypeface(TigiStyle.displayExtraBold());
        name.setTextColor(ink());
        name.setGravity(Gravity.CENTER);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        identity.addView(name, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 24, 10, 24, 0));
        if (!TextUtils.isEmpty(username)) {
            final TextView handle = new TextView(context);
            handle.setText("@" + username);
            handle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            handle.setTextColor(meta());
            handle.setSingleLine(true);
            handle.setEllipsize(TextUtils.TruncateAt.END);
            identity.addView(handle, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 24, 2, 24, 0));
        }
        final TextView edit = new TextView(context);
        edit.setText(LocaleController.getString(R.string.NilakEditIdentity));
        edit.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        edit.setTypeface(TigiStyle.displayBold());
        edit.setTextColor(TigiStyle.accent());
        edit.setGravity(Gravity.CENTER);
        edit.setPadding(dp(18), 0, dp(18), 0);
        edit.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(18), Theme.multAlpha(TigiStyle.accent(), 0.12f), Theme.multAlpha(TigiStyle.accent(), 0.22f)));
        edit.setOnClickListener(v -> presentFragment(new UserInfoActivity()));
        identity.addView(edit, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 36, Gravity.CENTER_HORIZONTAL, 0, 12, 0, 0));
        return identity;
    }

    private LinearLayout card(Context context) {
        final LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Theme.createRoundRectDrawable(dp(CARD_RADIUS), cardColor()));
        card.setClipToOutline(true);
        if (TigiLilac.on()) {
            card.setElevation(dp(1));
        }
        column.addView(card, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        return card;
    }

    private void section(Context context, int text) {
        final TextView view = new TextView(context);
        view.setText(LocaleController.getString(text));
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        view.setTypeface(TigiStyle.displayBold());
        view.setTextColor(meta());
        view.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        view.setPadding(dp(6), dp(20), dp(6), dp(8));
        androidx.core.view.ViewCompat.setAccessibilityHeading(view, true);
        column.addView(view, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
    }

    /** A label over its value; a tap opens Telegram's profile editor */
    private void field(Context context, LinearLayout card, int label, String value, boolean hasDivider) {
        final LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(10), dp(16), dp(10));
        box.setBackground(Theme.getSelectorDrawable(false));
        final TextView l = new TextView(context);
        l.setText(LocaleController.getString(label));
        l.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        l.setTextColor(meta());
        l.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        final TextView v = new TextView(context);
        v.setText(value);
        v.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f);
        v.setTextColor(ink());
        v.setMaxLines(3);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        box.addView(l, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        box.addView(v, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));
        box.setOnClickListener(x -> presentFragment(new UserInfoActivity()));
        card.addView(box);
        if (hasDivider) {
            divider(context, card, 16);
        }
    }

    private void row(Context context, LinearLayout card, int icon, int text, String value, boolean hasDivider, Runnable onClick) {
        final LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(52));
        row.setPadding(dp(14), 0, dp(14), 0);
        row.setBackground(Theme.getSelectorDrawable(false));
        final ImageView iconView = new ImageView(context);
        iconView.setScaleType(ImageView.ScaleType.CENTER);
        iconView.setImageResource(icon);
        iconView.setColorFilter(new PorterDuffColorFilter(TigiStyle.accent(), PorterDuff.Mode.SRC_IN));
        iconView.setBackground(Theme.createRoundRectDrawable(dp(10), Theme.multAlpha(TigiStyle.accent(), 0.12f)));
        final TextView label = new TextView(context);
        label.setText(LocaleController.getString(text));
        label.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f);
        label.setTextColor(ink());
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        final TextView right = new TextView(context);
        right.setText((value != null ? value + "  " : "") + (LocaleController.isRTL ? "‹" : "›"));
        right.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        right.setTextColor(meta());
        right.setSingleLine(true);
        right.setEllipsize(TextUtils.TruncateAt.END);
        right.setMaxWidth(dp(170));
        // The app lays out right-to-left by hand
        if (LocaleController.isRTL) {
            row.addView(right, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
            row.addView(label, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 8, 0, 12, 0));
            row.addView(iconView, LayoutHelper.createLinear(ROW_ICON_SIZE, ROW_ICON_SIZE));
        } else {
            row.addView(iconView, LayoutHelper.createLinear(ROW_ICON_SIZE, ROW_ICON_SIZE));
            row.addView(label, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 12, 0, 8, 0));
            row.addView(right, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        }
        row.setOnClickListener(v -> onClick.run());
        card.addView(row);
        if (hasDivider) {
            divider(context, card, 14 + ROW_ICON_SIZE + 12);
        }
    }

    private void toggle(Context context, LinearLayout card, int text, int info, boolean checked, Utilities.Callback<Boolean> onChange) {
        final org.telegram.ui.Cells.TextCheckCell cell = new org.telegram.ui.Cells.TextCheckCell(context);
        cell.setTextAndValueAndCheck(LocaleController.getString(text), LocaleController.getString(info), checked, true, false);
        cell.setBackground(Theme.getSelectorDrawable(false));
        cell.setOnClickListener(v -> {
            final boolean value = !cell.isChecked();
            cell.setChecked(value);
            onChange.run(value);
        });
        card.addView(cell);
    }

    /** A thin line between rows, starting after the icon */
    private void divider(Context context, LinearLayout card, int startDp) {
        final View line = new View(context);
        line.setBackgroundColor(Theme.multAlpha(meta(), 0.18f));
        card.addView(line, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1, LocaleController.isRTL ? 0 : startDp, 0, LocaleController.isRTL ? startDp : 0, 0));
    }
}
