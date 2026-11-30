package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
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
import org.telegram.messenger.R;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;

/**
 * One post's insights: views against the person's average, reactions by emoji, comments and shares, with the post
 * itself one tap away and Telegram's detailed post statistics when the server offers them.
 */
public class TigiPostInsightsActivity extends BaseFragment {

    private static final int MAX_REACTIONS = 4;
    private static final int PREVIEW_SIZE = 64;

    private final TigiCreatorStats.Post post;
    private final float averageViews;

    public TigiPostInsightsActivity(TigiCreatorStats.Post post, float averageViews) {
        super();
        this.post = post;
        this.averageViews = averageViews;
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
        title.setText(LocaleController.getString(R.string.NilakPostInsights));
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
        title.setTypeface(TigiStyle.displayExtraBold());
        title.setTextColor(ink());
        title.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        androidx.core.view.ViewCompat.setAccessibilityHeading(title, true);
        bar.addView(title, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 4, 0, 12, 0));
        page.addView(bar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 56));

        final ScrollView scroll = new ScrollView(context);
        final LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(12), dp(4), dp(12), dp(28));
        scroll.addView(column);
        page.addView(scroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 0, 1f));
        root.addView(page, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        fragmentView = root;
        build(context, column);
        return fragmentView;
    }

    private void build(Context context, LinearLayout column) {
        // The post: its picture and first line, and when it went out; a tap opens it
        final LinearLayout head = card(context, column);
        final LinearLayout headRow = new LinearLayout(context);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        final View thumb = TigiDashboardActivity.thumbnail(context, post.message, post.type);
        final LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        final TextView name = new TextView(context);
        final String text = TigiCreatorStats.titleOf(post.message);
        name.setText(TextUtils.isEmpty(text) ? LocaleController.getString(R.string.NilakPostInsights) : text);
        name.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f);
        name.setTypeface(TigiStyle.displayBold());
        name.setTextColor(ink());
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        final TextView when = new TextView(context);
        when.setText(LocaleController.formatDateAudio(post.date, true));
        when.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        when.setTextColor(meta());
        texts.addView(name);
        texts.addView(when);
        if (LocaleController.isRTL) {
            name.setGravity(Gravity.RIGHT);
            when.setGravity(Gravity.RIGHT);
            headRow.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 12, 0));
            headRow.addView(thumb, LayoutHelper.createLinear(PREVIEW_SIZE, PREVIEW_SIZE));
        } else {
            headRow.addView(thumb, LayoutHelper.createLinear(PREVIEW_SIZE, PREVIEW_SIZE));
            headRow.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 12, 0, 0, 0));
        }
        head.addView(headRow);
        head.setForeground(Theme.createRadSelectorDrawable(Theme.getColor(Theme.key_listSelector), 20, 20));
        head.setOnClickListener(v -> openPost());

        // Views, against the average of the person's recent posts
        final LinearLayout views = card(context, column);
        final TextView viewsLabel = new TextView(context);
        viewsLabel.setText(LocaleController.getString(R.string.NilakStatViews));
        viewsLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        viewsLabel.setTextColor(meta());
        final TextView viewsNumber = new TextView(context);
        viewsNumber.setText(LocaleController.formatNumber(post.views, ','));
        viewsNumber.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 28);
        viewsNumber.setTypeface(TigiStyle.displayExtraBold());
        viewsNumber.setTextColor(ink());
        views.addView(viewsLabel);
        views.addView(viewsNumber, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 4, 0, 0));
        if (averageViews > 0) {
            final float ratio = post.views / averageViews;
            final TextView compare = new TextView(context);
            compare.setText(LocaleController.formatString(R.string.NilakTimesAverage, String.format(java.util.Locale.US, "%.1f", ratio)));
            compare.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            compare.setTextColor(ratio >= 1f ? Theme.getColor(Theme.key_windowBackgroundWhiteGreenText) : meta());
            views.addView(compare, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));
        }
        if (LocaleController.isRTL) {
            for (int i = 0; i < views.getChildCount(); i++) {
                ((TextView) views.getChildAt(i)).setGravity(Gravity.RIGHT);
            }
        }

        // Reactions by emoji, comments, shares
        final LinearLayout counts = card(context, column);
        counts.addView(row(context, LocaleController.getString(R.string.NilakReactions), reactionsText(), false));
        counts.addView(row(context, LocaleController.getString(R.string.NilakComments), LocaleController.formatShortNumber(post.comments, null), true));
        counts.addView(row(context, LocaleController.getString(R.string.NilakStatShares), LocaleController.formatShortNumber(post.shares, null), true));

        final LinearLayout actions = card(context, column);
        actions.setPadding(0, dp(4), 0, dp(4));
        actions.addView(action(context, R.drawable.msg_openin, R.string.NilakOpenPost, this::openPost));
        final TLRPC.Chat channel = getMessagesController().getChat(-post.message.getDialogId());
        final TLRPC.ChatFull full = channel != null ? getMessagesController().getChatFull(channel.id) : null;
        if (full != null && full.can_view_stats) {
            actions.addView(action(context, R.drawable.msg_stats, R.string.NilakDetailedPostStats,
                () -> presentFragment(new MessageStatisticActivity(post.message, channel.id, false))));
        }
    }

    private String reactionsText() {
        final TLRPC.MessageReactions reactions = post.message.messageOwner.reactions;
        if (reactions == null || reactions.results.isEmpty()) {
            return "0";
        }
        final StringBuilder text = new StringBuilder();
        int shown = 0;
        int other = 0;
        for (TLRPC.ReactionCount count : reactions.results) {
            if (shown < MAX_REACTIONS && count.reaction instanceof TLRPC.TL_reactionEmoji) {
                if (text.length() > 0) {
                    text.append("   ");
                }
                text.append(((TLRPC.TL_reactionEmoji) count.reaction).emoticon).append(' ').append(LocaleController.formatShortNumber(count.count, null));
                shown++;
            } else {
                other += count.count;
            }
        }
        if (other > 0) {
            text.append(text.length() > 0 ? "   +" : "").append(LocaleController.formatShortNumber(other, null));
        }
        return text.toString();
    }

    private void openPost() {
        final Bundle args = new Bundle();
        args.putLong("chat_id", -post.message.getDialogId());
        args.putInt("message_id", post.message.getId());
        presentFragment(new ChatActivity(args));
    }

    private LinearLayout card(Context context, LinearLayout column) {
        final LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        card.setBackground(Theme.createRoundRectDrawable(dp(20), cardColor()));
        if (TigiLilac.on()) {
            card.setElevation(dp(1));
        }
        column.addView(card, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 12));
        return card;
    }

    private View row(Context context, String label, String value, boolean hasDivider) {
        final LinearLayout wrap = new LinearLayout(context);
        wrap.setOrientation(LinearLayout.VERTICAL);
        if (hasDivider) {
            final View line = new View(context);
            line.setBackgroundColor(Theme.multAlpha(meta(), 0.16f));
            wrap.addView(line, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1));
        }
        final LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));
        final TextView name = new TextView(context);
        name.setText(label);
        name.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        name.setTextColor(ink());
        final TextView number = new TextView(context);
        number.setText(value);
        number.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        number.setTypeface(TigiStyle.displayBold());
        number.setTextColor(ink());
        if (LocaleController.isRTL) {
            row.addView(number);
            row.addView(name, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 12, 0, 0, 0));
            name.setGravity(Gravity.RIGHT);
        } else {
            row.addView(name, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 12, 0));
            row.addView(number);
        }
        wrap.addView(row);
        return wrap;
    }

    private View action(Context context, int icon, int text, Runnable onClick) {
        final LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(50));
        row.setPadding(dp(16), 0, dp(16), 0);
        row.setBackground(Theme.getSelectorDrawable(false));
        final ImageView iconView = new ImageView(context);
        iconView.setScaleType(ImageView.ScaleType.CENTER);
        iconView.setImageResource(icon);
        iconView.setColorFilter(new android.graphics.PorterDuffColorFilter(TigiStyle.accent(), android.graphics.PorterDuff.Mode.SRC_IN));
        final TextView label = new TextView(context);
        label.setText(LocaleController.getString(text));
        label.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        label.setTypeface(TigiStyle.displayBold());
        label.setTextColor(TigiStyle.accent());
        if (LocaleController.isRTL) {
            label.setGravity(Gravity.RIGHT);
            row.addView(label, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 12, 0));
            row.addView(iconView, LayoutHelper.createLinear(24, 24));
        } else {
            row.addView(iconView, LayoutHelper.createLinear(24, 24));
            row.addView(label, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 12, 0, 0, 0));
        }
        row.setOnClickListener(v -> onClick.run());
        return row;
    }
}
