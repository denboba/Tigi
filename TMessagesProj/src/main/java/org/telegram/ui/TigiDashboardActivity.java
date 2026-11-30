package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Shader;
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
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RadialProgressView;

import java.util.ArrayList;

/**
 * The creator dashboard: how the person's posts do over 7, 30 or 90 days. Views, followers, reactions and shares,
 * views by day, the hours their posts do best, top posts and which kinds of post work. Telegram's own statistics
 * (online hours, languages, where followers come from) open from the last card once the server offers them.
 */
public class TigiDashboardActivity extends BaseFragment {

    private static final int[] PERIODS = {7, 30, 90};
    private static final int[] PERIOD_NAMES = {R.string.NilakLast7Days, R.string.NilakLast30Days, R.string.NilakLast90Days};
    private static final int[] TYPE_NAMES = {R.string.NilakTypePhoto, R.string.NilakTypeVideo, R.string.NilakTypeBarruu, R.string.NilakTypeText};
    private static final int TOP_POSTS = 3;
    private static final int BEST_TIME_MIN_POSTS = 8;
    private static final int CHART_SLICES_WEEK = 7;
    private static final int CHART_SLICES_LONG = 13;
    private static final int THUMB_SIZE = 46;
    private static final int TILE_ICON_SIZE = 28;

    private int period;
    private TigiCreatorStats.Data data;
    private LinearLayout column;
    private TextView periodChip;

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
        bar.setPadding(0, 0, dp(12), 0);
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
        title.setText(LocaleController.getString(R.string.NilakDashboard));
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
        title.setTypeface(TigiStyle.displayExtraBold());
        title.setTextColor(ink());
        title.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        androidx.core.view.ViewCompat.setAccessibilityHeading(title, true);
        bar.addView(title, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 4, 0, 8, 0));
        periodChip = new TextView(context);
        periodChip.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        periodChip.setTypeface(TigiStyle.displayBold());
        periodChip.setTextColor(TigiStyle.accent());
        periodChip.setGravity(Gravity.CENTER);
        periodChip.setPadding(dp(12), 0, dp(10), 0);
        periodChip.setCompoundDrawablePadding(dp(2));
        periodChip.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(16), cardColor(), Theme.multAlpha(TigiStyle.accent(), 0.15f)));
        periodChip.setOnClickListener(v -> showPeriods());
        bar.addView(periodChip, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 32));
        page.addView(bar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 56));

        final ScrollView scroll = new ScrollView(context);
        column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(12), dp(4), dp(12), dp(28));
        scroll.addView(column);
        page.addView(scroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 0, 1f));
        root.addView(page, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        fragmentView = root;
        bindPeriodChip();
        load();
        return fragmentView;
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

    private void bindPeriodChip() {
        periodChip.setText(LocaleController.getString(PERIOD_NAMES[period]));
        final android.graphics.drawable.Drawable arrow = androidx.core.content.ContextCompat.getDrawable(periodChip.getContext(), R.drawable.ic_arrow_drop_down).mutate();
        arrow.setColorFilter(new PorterDuffColorFilter(TigiStyle.accent(), PorterDuff.Mode.SRC_IN));
        periodChip.setCompoundDrawablesWithIntrinsicBounds(null, null, arrow, null);
    }

    private void showPeriods() {
        final org.telegram.ui.Components.ItemOptions options = org.telegram.ui.Components.ItemOptions.makeOptions(this, periodChip);
        for (int i = 0; i < PERIODS.length; i++) {
            final int index = i;
            options.addChecked(i == period, LocaleController.getString(PERIOD_NAMES[i]), () -> {
                period = index;
                bindPeriodChip();
                build();
            });
        }
        options.setGravity(LocaleController.isRTL ? Gravity.LEFT : Gravity.RIGHT).show();
    }

    private void load() {
        final TLRPC.Chat channel = TigiPosting.ownChannel(currentAccount);
        if (channel != null && getMessagesController().getChatFull(channel.id) == null) {
            getMessagesController().loadFullChat(channel.id, classGuid, true);
        }
        column.removeAllViews();
        final RadialProgressView progress = new RadialProgressView(getParentActivity());
        progress.setProgressColor(TigiStyle.accent());
        column.addView(progress, LayoutHelper.createLinear(40, 40, Gravity.CENTER_HORIZONTAL, 0, 80, 0, 0));
        TigiCreatorStats.load(currentAccount, channel, true, loaded -> {
            if (isFinishing() || column == null) {
                return;
            }
            data = loaded;
            build();
        });
    }

    private void build() {
        if (data == null || getParentActivity() == null) {
            return;
        }
        column.removeAllViews();
        final Context context = getParentActivity();
        final TLRPC.Chat channel = TigiPosting.ownChannel(currentAccount);
        if (channel == null || data.posts.isEmpty()) {
            empty(context, R.string.NilakDashboardEmpty, true);
            return;
        }
        final int now = getConnectionsManager().getCurrentTime();
        final int days = PERIODS[period];
        final ArrayList<TigiCreatorStats.Post> posts = TigiCreatorStats.inPeriod(data, now, days, 0);
        final boolean hasPrevious = TigiCreatorStats.knowsPrevious(data, now, days);
        final ArrayList<TigiCreatorStats.Post> previous = hasPrevious ? TigiCreatorStats.inPeriod(data, now, days, days) : null;
        final TLRPC.ChatFull full = getMessagesController().getChatFull(channel.id);

        // Four tiles: views, followers, reactions, shares
        final LinearLayout rowOne = new LinearLayout(context);
        final LinearLayout rowTwo = new LinearLayout(context);
        final int views = TigiCreatorStats.sumViews(posts);
        final int reactions = TigiCreatorStats.sumReactions(posts);
        final int shares = TigiCreatorStats.sumShares(posts);
        rowOne.addView(tile(context, R.drawable.msg_views, R.string.NilakStatViews, views, previous != null ? TigiCreatorStats.sumViews(previous) : -1),
            LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 5, 0));
        rowOne.addView(tile(context, R.drawable.msg_groups, R.string.TigiProfileFollowers, full != null ? Math.max(0, full.participants_count - 1) : -1, -1),
            LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 5, 0, 0, 0));
        rowTwo.addView(tile(context, R.drawable.msg_reactions2, R.string.NilakReactions, reactions, previous != null ? TigiCreatorStats.sumReactions(previous) : -1),
            LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 5, 0));
        rowTwo.addView(tile(context, R.drawable.msg_forward, R.string.NilakStatShares, shares, previous != null ? TigiCreatorStats.sumShares(previous) : -1),
            LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 5, 0, 0, 0));
        column.addView(rowOne, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));
        column.addView(rowTwo, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 12));

        if (posts.isEmpty()) {
            empty(context, R.string.NilakDashboardNoPeriod, false);
        } else {
            // Views of the posts published on each day (each week for 90 days)
            final LinearLayout chartCard = card(context);
            chartCard.addView(heading(context, LocaleController.getString(R.string.NilakViewsByDay)));
            final int slices = days == 7 ? CHART_SLICES_WEEK : CHART_SLICES_LONG;
            chartCard.addView(new ChartView(context, TigiCreatorStats.viewsBySlice(posts, now, days, slices), now, days),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 120, 0, 8, 0, 0));

            final int bestHour = TigiCreatorStats.bestHour(posts, BEST_TIME_MIN_POSTS);
            if (bestHour >= 0) {
                bestTime(context, bestHour);
            }

            final LinearLayout topCard = card(context);
            topCard.addView(heading(context, LocaleController.getString(R.string.NilakTopPosts)));
            final float average = TigiCreatorStats.averageViews(data);
            final ArrayList<TigiCreatorStats.Post> top = TigiCreatorStats.top(posts, TOP_POSTS);
            for (int i = 0; i < top.size(); i++) {
                topCard.addView(postRow(context, top.get(i), average, i > 0));
            }

            final float[] byType = TigiCreatorStats.averageByType(posts);
            int typesWithPosts = 0;
            for (float value : byType) {
                if (value >= 0) {
                    typesWithPosts++;
                }
            }
            if (typesWithPosts >= 2) {
                final LinearLayout typesCard = card(context);
                typesCard.addView(heading(context, LocaleController.getString(R.string.NilakWhatWorks)));
                boolean isFirst = true;
                for (int i = 0; i < byType.length; i++) {
                    if (byType[i] >= 0) {
                        typesCard.addView(valueRow(context, LocaleController.getString(TYPE_NAMES[i]),
                            LocaleController.formatShortNumber((int) byType[i], null), LocaleController.getString(R.string.NilakAvgViews), !isFirst));
                        isFirst = false;
                    }
                }
            }
        }
        detailedStats(context, channel, full);
    }

    private void empty(Context context, int text, boolean canCreate) {
        final LinearLayout box = card(context);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(20), dp(22), dp(20), dp(20));
        final TextView label = new TextView(context);
        label.setText(LocaleController.getString(text));
        label.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        label.setTextColor(meta());
        label.setGravity(Gravity.CENTER);
        box.addView(label, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        if (canCreate) {
            box.addView(primaryButton(context, R.string.NilakStartPost, () -> TigiCreateSheet.openCompose(this)),
                LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 38, Gravity.CENTER_HORIZONTAL, 0, 14, 0, 0));
        }
    }

    private LinearLayout card(Context context) {
        final LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(12));
        card.setBackground(Theme.createRoundRectDrawable(dp(20), cardColor()));
        if (TigiLilac.on()) {
            card.setElevation(dp(1));
        }
        column.addView(card, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 12));
        return card;
    }

    private View heading(Context context, String text) {
        final TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f);
        view.setTypeface(TigiStyle.displayBold());
        view.setTextColor(ink());
        view.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        androidx.core.view.ViewCompat.setAccessibilityHeading(view, true);
        return view;
    }

    private ImageView iconTile(Context context, int icon, int sizeDp) {
        final ImageView tile = new ImageView(context);
        tile.setScaleType(ImageView.ScaleType.CENTER);
        tile.setImageResource(icon);
        tile.setColorFilter(new PorterDuffColorFilter(TigiStyle.accent(), PorterDuff.Mode.SRC_IN));
        tile.setBackground(Theme.createRoundRectDrawable(dp(9), Theme.multAlpha(TigiStyle.accent(), 0.12f)));
        tile.setLayoutParams(LayoutHelper.createLinear(sizeDp, sizeDp));
        return tile;
    }

    /** A number with its label and, when the period before is known, the change from it */
    private View tile(Context context, int icon, int label, int value, int previousValue) {
        final LinearLayout tile = new LinearLayout(context);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setPadding(dp(14), dp(12), dp(14), dp(12));
        tile.setBackground(Theme.createRoundRectDrawable(dp(18), cardColor()));
        if (TigiLilac.on()) {
            tile.setElevation(dp(1));
        }
        final LinearLayout top = new LinearLayout(context);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        final TextView name = new TextView(context);
        name.setText(LocaleController.getString(label));
        name.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        name.setTextColor(meta());
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        if (LocaleController.isRTL) {
            top.addView(name, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 8, 0));
            top.addView(iconTile(context, icon, TILE_ICON_SIZE));
            name.setGravity(Gravity.RIGHT);
        } else {
            top.addView(iconTile(context, icon, TILE_ICON_SIZE));
            top.addView(name, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 8, 0, 0, 0));
        }
        tile.addView(top, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        final TextView number = new TextView(context);
        number.setText(value >= 0 ? LocaleController.formatShortNumber(value, null) : "–");
        number.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 23);
        number.setTypeface(TigiStyle.displayExtraBold());
        number.setTextColor(ink());
        number.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        tile.addView(number, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 8, 0, 0));
        final TextView change = new TextView(context);
        change.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        change.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        if (previousValue > 0 && value >= 0) {
            final int percent = Math.round((value - previousValue) * 100f / previousValue);
            change.setText(LocaleController.formatString(R.string.NilakVsLastPeriod, (percent >= 0 ? "▲ " : "▼ ") + Math.abs(percent) + "%"));
            change.setTextColor(percent >= 0 ? Theme.getColor(Theme.key_windowBackgroundWhiteGreenText) : Theme.getColor(Theme.key_text_RedRegular));
        } else {
            change.setText(label == R.string.TigiProfileFollowers ? LocaleController.getString(R.string.NilakStatTotal) : " ");
            change.setTextColor(meta());
        }
        tile.addView(change, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 1, 0, 0));
        return tile;
    }

    /** "Best time: 8 – 10 PM": when the person's own posts got the most views, with a way to post */
    private void bestTime(Context context, int hour) {
        final LinearLayout box = card(context);
        final LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        final TextView main = new TextView(context);
        main.setText(LocaleController.formatString(R.string.NilakBestTime, hourText(hour) + " – " + hourText((hour + 2) % 24)));
        main.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        main.setTypeface(TigiStyle.displayBold());
        main.setTextColor(ink());
        final TextView info = new TextView(context);
        info.setText(LocaleController.getString(R.string.NilakBestTimeInfo));
        info.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        info.setTextColor(meta());
        texts.addView(main);
        texts.addView(info);
        final View button = primaryButton(context, R.string.NilakDashboardCreatePost, () -> TigiCreateSheet.openCompose(this));
        final ImageView tile = iconTile(context, R.drawable.msg_calendar2, 36);
        if (LocaleController.isRTL) {
            main.setGravity(Gravity.RIGHT);
            info.setGravity(Gravity.RIGHT);
            row.addView(button, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 36));
            row.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 10, 0, 10, 0));
            row.addView(tile);
        } else {
            row.addView(tile);
            row.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 10, 0, 10, 0));
            row.addView(button, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 36));
        }
        box.addView(row);
    }

    private String hourText(int hour) {
        final java.util.Calendar calendar = java.util.Calendar.getInstance();
        calendar.set(java.util.Calendar.HOUR_OF_DAY, hour);
        calendar.set(java.util.Calendar.MINUTE, 0);
        return LocaleController.getInstance().getFormatterDay().format(calendar.getTimeInMillis());
    }

    private TextView primaryButton(Context context, int text, Runnable onClick) {
        final TextView button = new TextView(context);
        button.setText(LocaleController.getString(text));
        button.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        button.setTypeface(TigiStyle.displayBold());
        button.setTextColor(0xFFFFFFFF);
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(14), 0, dp(14), 0);
        button.setBackground(TigiStyle.primaryPill(14));
        button.setOnClickListener(v -> onClick.run());
        return button;
    }

    /** A top post: its picture (or kind), first line, kind and age, and views; a tap opens its insights */
    private View postRow(Context context, TigiCreatorStats.Post post, float average, boolean hasDivider) {
        final LinearLayout wrap = new LinearLayout(context);
        wrap.setOrientation(LinearLayout.VERTICAL);
        if (hasDivider) {
            divider(context, wrap);
        }
        final LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(9), 0, dp(9));
        row.setBackground(Theme.getSelectorDrawable(false));
        row.setOnClickListener(v -> presentFragment(new TigiPostInsightsActivity(post, average)));
        final View thumb = thumbnail(context, post.message, post.type);
        final LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        final TextView name = new TextView(context);
        final String title = TigiCreatorStats.titleOf(post.message);
        name.setText(TextUtils.isEmpty(title) ? LocaleController.getString(TYPE_NAMES[post.type]) : title);
        name.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        name.setTextColor(ink());
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        final TextView sub = new TextView(context);
        sub.setText(LocaleController.formatDateAudio(post.date, true));
        sub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        sub.setTextColor(meta());
        sub.setSingleLine(true);
        texts.addView(name);
        texts.addView(sub);
        final TextView count = new TextView(context);
        count.setText(LocaleController.formatShortNumber(post.views, null));
        count.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        count.setTypeface(TigiStyle.displayBold());
        count.setTextColor(ink());
        if (LocaleController.isRTL) {
            name.setGravity(Gravity.RIGHT);
            sub.setGravity(Gravity.RIGHT);
            row.addView(count);
            row.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 10, 0, 12, 0));
            row.addView(thumb, LayoutHelper.createLinear(THUMB_SIZE, THUMB_SIZE));
        } else {
            row.addView(thumb, LayoutHelper.createLinear(THUMB_SIZE, THUMB_SIZE));
            row.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 12, 0, 10, 0));
            row.addView(count);
        }
        wrap.addView(row);
        return wrap;
    }

    /** The post's own picture, or a lilac square with its kind's icon */
    static View thumbnail(Context context, MessageObject message, int type) {
        final TLRPC.PhotoSize size = message.photoThumbs != null ? FileLoader.getClosestPhotoSizeWithSize(message.photoThumbs, dp(THUMB_SIZE) * 2) : null;
        if (size != null && type != TigiCreatorStats.TYPE_TEXT) {
            final BackupImageView image = new BackupImageView(context);
            image.setRoundRadius(dp(12));
            image.setImage(ImageLocation.getForObject(size, message.photoThumbsObject), THUMB_SIZE + "_" + THUMB_SIZE, (android.graphics.drawable.Drawable) null, message);
            return image;
        }
        final ImageView tile = new ImageView(context);
        tile.setScaleType(ImageView.ScaleType.CENTER);
        tile.setImageResource(type == TigiCreatorStats.TYPE_BARRUU ? R.drawable.msg_edit : type == TigiCreatorStats.TYPE_VIDEO ? R.drawable.msg_photos : R.drawable.msg_channel);
        tile.setColorFilter(new PorterDuffColorFilter(TigiStyle.accent(), PorterDuff.Mode.SRC_IN));
        tile.setBackground(Theme.createRoundRectDrawable(dp(12), Theme.multAlpha(TigiStyle.accent(), 0.12f)));
        return tile;
    }

    private View valueRow(Context context, String label, String value, String unit, boolean hasDivider) {
        final LinearLayout wrap = new LinearLayout(context);
        wrap.setOrientation(LinearLayout.VERTICAL);
        if (hasDivider) {
            divider(context, wrap);
        }
        final LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));
        final TextView name = new TextView(context);
        name.setText(label);
        name.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        name.setTextColor(ink());
        final android.text.SpannableStringBuilder right = new android.text.SpannableStringBuilder(value);
        right.setSpan(new org.telegram.ui.Components.TypefaceSpan(TigiStyle.displayBold()), 0, right.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (unit != null) {
            final int start = right.length();
            right.append("  ").append(unit);
            right.setSpan(new android.text.style.ForegroundColorSpan(meta()), start, right.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            right.setSpan(new android.text.style.RelativeSizeSpan(0.85f), start, right.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        final TextView number = new TextView(context);
        number.setText(right);
        number.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        number.setTextColor(ink());
        if (LocaleController.isRTL) {
            row.addView(number);
            row.addView(name, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
            name.setGravity(Gravity.RIGHT);
        } else {
            row.addView(name, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
            row.addView(number);
        }
        wrap.addView(row);
        return wrap;
    }

    private void divider(Context context, LinearLayout parent) {
        final View line = new View(context);
        line.setBackgroundColor(Theme.multAlpha(meta(), 0.16f));
        parent.addView(line, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1));
    }

    /**
     * Telegram's own statistics (online hours, languages, where followers come from): open once the server offers
     * them for the channel, otherwise a note that they come with more followers
     */
    private void detailedStats(Context context, TLRPC.Chat channel, TLRPC.ChatFull full) {
        final boolean isAvailable = full != null && full.can_view_stats;
        final LinearLayout box = card(context);
        final LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        final TextView main = new TextView(context);
        main.setText(LocaleController.getString(R.string.NilakDetailedStats));
        main.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        main.setTypeface(TigiStyle.displayBold());
        main.setTextColor(ink());
        final TextView info = new TextView(context);
        info.setText(LocaleController.getString(isAvailable ? R.string.NilakDetailedStatsInfo : R.string.NilakDetailedStatsLocked));
        info.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        info.setTextColor(meta());
        texts.addView(main);
        texts.addView(info);
        final ImageView tile = iconTile(context, R.drawable.msg_stats, 36);
        if (LocaleController.isRTL) {
            main.setGravity(Gravity.RIGHT);
            info.setGravity(Gravity.RIGHT);
            row.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 10, 0));
            row.addView(tile);
        } else {
            row.addView(tile);
            row.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 10, 0, 0, 0));
        }
        box.addView(row);
        if (isAvailable) {
            box.setForeground(Theme.createRadSelectorDrawable(Theme.getColor(Theme.key_listSelector), 20, 20));
            box.setOnClickListener(v -> presentFragment(StatisticActivity.create(channel)));
        }
    }

    /** Views over the period as a soft line with a fill, with the first, middle and last dates under it */
    private class ChartView extends View {

        private final int[] values;
        private final String[] labels;
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final Path area = new Path();

        ChartView(Context context, int[] values, int now, int days) {
            super(context);
            this.values = values;
            final int day = 24 * 60 * 60;
            labels = new String[]{
                LocaleController.getInstance().getFormatterDayMonth().format((now - (long) days * day) * 1000L),
                LocaleController.getInstance().getFormatterDayMonth().format((now - (long) days * day / 2) * 1000L),
                LocaleController.getInstance().getFormatterDayMonth().format(now * 1000L)
            };
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(dp(2.5f));
            line.setStrokeCap(Paint.Cap.ROUND);
            line.setStrokeJoin(Paint.Join.ROUND);
            line.setColor(TigiStyle.accent());
            grid.setColor(Theme.multAlpha(meta(), 0.12f));
            grid.setStrokeWidth(dp(1));
            text.setColor(meta());
            text.setTextSize(dp(10.5f));
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            final float width = getWidth();
            final float bottom = getHeight() - dp(18);
            final float top = dp(8);
            for (int i = 0; i < 3; i++) {
                final float y = top + (bottom - top) * i / 2f;
                canvas.drawLine(0, y, width, y, grid);
            }
            int max = 1;
            for (int value : values) {
                max = Math.max(max, value);
            }
            path.reset();
            area.reset();
            final float step = values.length > 1 ? width / (values.length - 1) : width;
            float prevX = 0;
            float prevY = 0;
            for (int i = 0; i < values.length; i++) {
                final float x = i * step;
                final float y = bottom - (bottom - top) * values[i] / max;
                if (i == 0) {
                    path.moveTo(x, y);
                    area.moveTo(x, bottom);
                    area.lineTo(x, y);
                } else {
                    // A gentle curve between the points
                    final float mid = (prevX + x) / 2f;
                    path.cubicTo(mid, prevY, mid, y, x, y);
                    area.cubicTo(mid, prevY, mid, y, x, y);
                }
                prevX = x;
                prevY = y;
            }
            area.lineTo(prevX, bottom);
            area.close();
            fill.setShader(new LinearGradient(0, top, 0, bottom, Theme.multAlpha(TigiStyle.accent(), 0.28f), Theme.multAlpha(TigiStyle.accent(), 0f), Shader.TileMode.CLAMP));
            canvas.drawPath(area, fill);
            canvas.drawPath(path, line);
            final float labelY = getHeight() - dp(3);
            text.setTextAlign(Paint.Align.LEFT);
            canvas.drawText(labels[0], 0, labelY, text);
            text.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(labels[1], width / 2f, labelY, text);
            text.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText(labels[2], width, labelY, text);
        }
    }
}
