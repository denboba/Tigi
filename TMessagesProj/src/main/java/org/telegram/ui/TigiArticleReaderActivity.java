package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.text.method.LinkMovementMethod;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.VideoView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageLoader;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserObject;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.browser.Browser;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RadialProgressView;
import org.telegram.ui.Components.Reactions.ReactionsLayoutInBubble;

import java.io.File;
import java.util.ArrayList;

/**
 * Nilak article reader: downloads the article's package (one Telegram file), unpacks it and lays it out natively:
 * cover, title, subtitle, author and reading time, then the body blocks with photos, videos, quotes, callouts, lists,
 * code and link cards. Text size can be changed (kept for all articles), a thin bar shows reading progress, and
 * Comments and Share sit at the end. Also opens a composer draft for preview.
 */
public class TigiArticleReaderActivity extends BaseFragment {

    private static final String KEY_TEXT_SCALE = "nilak_reader_scale";
    private static final float[] SCALES = {0.9f, 1f, 1.15f, 1.3f};
    private static final int PAGE_MARGIN = 12;
    private static final int CARD_PADDING = 20;
    /** The page margins and the card's padding on both sides: what is left is the text width */
    private static final int CONTENT_MARGINS = 2 * (PAGE_MARGIN + CARD_PADDING);
    private static final int CARD_RADIUS = 24;
    private static final int COVER_OVERLAP = 30;
    private static final int MEDIA_RADIUS = 18;
    private static final int BLOCK_GAP = 14;
    private static final int AUTHOR_AVATAR = 40;
    private static final int MORE_FROM_LIMIT = 4;
    private static final int MORE_FROM_SEARCH = 30;
    private static final String HEART = "❤";
    private static final int[][] MORE_FROM_COLORS = {{0xFFFBA88A, 0xFFEE6E9C}, {0xFF4A2A86, 0xFF8A5CDB}, {0xFF57B8A6, 0xFF3B7FD6}, {0xFFF2B84B, 0xFFE0703A}};

    private MessageObject message;
    private TLRPC.Chat chat;
    private File draftDir;

    private FrameLayout root;
    private ScrollView scroll;
    private LinearLayout column;
    /** Reactions and actions under the article; rebuilt when a reaction changes */
    private LinearLayout endCard;
    private LinearLayout moreFrom;
    private View progressBar;
    private TextView statusView;
    private RadialProgressView spinner;
    private File articleDir;
    private TigiArticle.Meta meta;
    private ArrayList<TigiArticle.Block> blocks;
    private boolean destroyed;
    private VideoView playing;
    /** Messages behind the article's t.me media links, loaded once. */
    private final java.util.HashMap<String, MessageObject> linked = new java.util.HashMap<>();
    private TigiInlinePlayer inlinePlayer;

    public static void open(BaseFragment fragment, MessageObject message) {
        if (fragment == null || message == null || !TigiArticle.isArticle(message)) {
            return;
        }
        final TigiArticleReaderActivity reader = new TigiArticleReaderActivity();
        reader.message = message;
        fragment.presentFragment(reader);
    }

    /** Preview of a composer draft folder (manifest.json, article.md, media/). */
    public static void preview(BaseFragment fragment, File dir) {
        final TigiArticleReaderActivity reader = new TigiArticleReaderActivity();
        reader.draftDir = dir;
        fragment.presentFragment(reader);
    }

    @Override
    public boolean onFragmentCreate() {
        if (message != null) {
            chat = getMessagesController().getChat(-message.getDialogId());
        }
        return (message != null || draftDir != null) && super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        destroyed = true;
        AndroidUtilities.cancelRunOnUIThread(poller);
        if (playing != null) {
            playing.stopPlayback();
        }
        if (inlinePlayer != null) {
            inlinePlayer.stop();
        }
        super.onFragmentDestroy();
    }

    @Override
    public void onPause() {
        super.onPause();
        if (message != null && meta != null && restored) {
            TigiReadingProgress.save(currentAccount, message, meta.title, readFraction());
        }
        if (playing != null && playing.isPlaying()) {
            playing.pause();
        }
        if (inlinePlayer != null) {
            inlinePlayer.pause();
        }
    }

    private float scale() {
        final int index = MessagesController.getGlobalMainSettings().getInt(KEY_TEXT_SCALE, 1);
        return SCALES[Math.max(0, Math.min(SCALES.length - 1, index))];
    }

    @Override
    public View createView(Context context) {
        actionBar.setAddToContainer(false);
        root = new FrameLayout(context);
        if (TigiLilac.on()) {
            // the lilac page, like the rest of Nilak
            root.setBackground(TigiLilac.page());
        } else {
            root.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        }
        final LinearLayout outer = new LinearLayout(context);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(0, AndroidUtilities.statusBarHeight, 0, 0);

        final LinearLayout bar = new LinearLayout(context);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(barIcon(context, R.drawable.ic_ab_back, R.string.AccDescrGoBack, v -> finishFragment(), LocaleController.isRTL), LayoutHelper.createLinear(48, 52));
        final TextView barTitle = new TextView(context);
        barTitle.setText(LocaleController.getString(draftDir != null ? R.string.NilakArticlePreview : R.string.NilakArticleLabel));
        barTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        barTitle.setTypeface(TigiStyle.displayBold());
        barTitle.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        bar.addView(barTitle, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 4, 0, 0, 0));
        final TextView textSize = new TextView(context);
        textSize.setText("Aa");
        textSize.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        textSize.setTypeface(TigiStyle.displayExtraBold());
        textSize.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        textSize.setGravity(Gravity.CENTER);
        textSize.setContentDescription(LocaleController.getString(R.string.NilakTextSize));
        textSize.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), Theme.RIPPLE_MASK_CIRCLE_20DP));
        textSize.setOnClickListener(v -> {
            final int index = (MessagesController.getGlobalMainSettings().getInt(KEY_TEXT_SCALE, 1) + 1) % SCALES.length;
            MessagesController.getGlobalMainSettings().edit().putInt(KEY_TEXT_SCALE, index).apply();
            render();
        });
        bar.addView(textSize, LayoutHelper.createLinear(48, 48));
        if (message != null) {
            bar.addView(barIcon(context, R.drawable.tigi_share_24, R.string.ShareFile, v -> share(), false), LayoutHelper.createLinear(48, 48, 0, 0, 6, 0));
        }
        outer.addView(bar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 52));

        final FrameLayout track = new FrameLayout(context);
        track.setBackgroundColor(Theme.getColor(Theme.key_divider));
        progressBar = new View(context);
        progressBar.setBackgroundColor(TigiStyle.accent());
        progressBar.setPivotX(LocaleController.isRTL ? AndroidUtilities.displaySize.x : 0);
        progressBar.setScaleX(0f);
        track.addView(progressBar, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        outer.addView(track, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 2));

        scroll = new ScrollView(context);
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> updateProgress());
        column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(PAGE_MARGIN), dp(8), dp(PAGE_MARGIN), dp(40) + AndroidUtilities.navigationBarHeight);
        scroll.addView(column);
        outer.addView(scroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 0, 1f));
        root.addView(outer, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        spinner = new RadialProgressView(context);
        spinner.setProgressColor(TigiStyle.accent());
        root.addView(spinner, LayoutHelper.createFrame(44, 44, Gravity.CENTER));
        statusView = new TextView(context);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        statusView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        statusView.setGravity(Gravity.CENTER);
        statusView.setPadding(dp(32), 0, dp(32), 0);
        root.addView(statusView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER, 0, 64, 0, 0));

        fragmentView = root;
        start();
        return root;
    }

    private View barIcon(Context context, int icon, int description, View.OnClickListener onClick, boolean mirror) {
        final ImageView view = new ImageView(context);
        view.setScaleType(ImageView.ScaleType.CENTER);
        view.setImageResource(icon);
        view.setColorFilter(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        view.setContentDescription(LocaleController.getString(description));
        view.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), Theme.RIPPLE_MASK_CIRCLE_20DP));
        view.setOnClickListener(onClick);
        if (mirror) {
            view.setScaleX(-1f);
        }
        return view;
    }

    /* loading */

    private final Runnable poller = this::poll;

    private void start() {
        if (draftDir != null) {
            articleDir = draftDir;
            loadParsed();
            return;
        }
        final File file = FileLoader.getInstance(currentAccount).getPathToMessage(message.messageOwner);
        if (file != null && file.exists() && file.length() > 0 && !isLoading()) {
            unpack(file);
            return;
        }
        FileLoader.getInstance(currentAccount).loadFile(message.getDocument(), message, FileLoader.PRIORITY_HIGH, 0);
        poll();
    }

    private boolean isLoading() {
        return FileLoader.getInstance(currentAccount).isLoadingFile(FileLoader.getAttachFileName(message.getDocument()));
    }

    /** Waits for the download, showing its progress; a stalled or failed download offers a retry. */
    private void poll() {
        if (destroyed) {
            return;
        }
        final File file = FileLoader.getInstance(currentAccount).getPathToMessage(message.messageOwner);
        if (file != null && file.exists() && file.length() > 0 && !isLoading()) {
            unpack(file);
            return;
        }
        if (!isLoading()) {
            spinner.setVisibility(View.GONE);
            statusView.setText(LocaleController.getString(R.string.NilakArticleLoadFailed));
            statusView.setOnClickListener(v -> {
                statusView.setOnClickListener(null);
                spinner.setVisibility(View.VISIBLE);
                FileLoader.getInstance(currentAccount).loadFile(message.getDocument(), message, FileLoader.PRIORITY_HIGH, 0);
                AndroidUtilities.runOnUIThread(poller, 500);
            });
            return;
        }
        final Float progress = ImageLoader.getInstance().getFileProgress(FileLoader.getAttachFileName(message.getDocument()));
        final int percent = progress != null ? Math.round(progress * 100) : 0;
        statusView.setText(LocaleController.formatString(R.string.NilakArticleLoading, percent, AndroidUtilities.formatFileSize(message.getDocument().size)));
        AndroidUtilities.runOnUIThread(poller, 400);
    }

    private void unpack(File file) {
        statusView.setText(LocaleController.getString(R.string.NilakArticleOpening));
        final File dir = new File(ApplicationLoader.applicationContext.getCacheDir(), "nilak_articles/" + message.getDocument().id);
        Utilities.globalQueue.postRunnable(() -> {
            boolean ok;
            try {
                // unpacked once per article; a stale folder (no body) is unpacked again
                if (!new File(dir, TigiArticle.BODY).exists()) {
                    TigiArticle.unpack(file, dir);
                }
                ok = new File(dir, TigiArticle.BODY).exists();
            } catch (Exception e) {
                FileLog.e(e);
                ok = false;
            }
            final boolean success = ok;
            AndroidUtilities.runOnUIThread(() -> {
                if (destroyed) {
                    return;
                }
                if (!success) {
                    spinner.setVisibility(View.GONE);
                    statusView.setText(LocaleController.getString(R.string.NilakArticleBroken));
                    return;
                }
                articleDir = dir;
                loadParsed();
            });
        });
    }

    private void loadParsed() {
        Utilities.globalQueue.postRunnable(() -> {
            final TigiArticle.Meta loadedMeta = TigiArticle.readMeta(articleDir);
            final ArrayList<TigiArticle.Block> parsed = TigiArticle.parse(TigiArticle.readBody(articleDir));
            AndroidUtilities.runOnUIThread(() -> {
                if (destroyed) {
                    return;
                }
                meta = loadedMeta;
                if (TextUtils.isEmpty(meta.title) && message != null) {
                    meta.title = TigiArticle.titleOf(message);
                }
                blocks = parsed;
                // photos and videos kept as Telegram links: fetch those messages (small) before laying out
                final ArrayList<String> refs = new ArrayList<>();
                if (TigiArticleMedia.isTelegramRef(meta.cover)) {
                    refs.add(meta.cover);
                }
                for (TigiArticle.Block block : parsed) {
                    if ((block.type == TigiArticle.BLOCK_IMAGE || block.type == TigiArticle.BLOCK_VIDEO) && TigiArticleMedia.isTelegramRef(block.path)) {
                        refs.add(block.path);
                    }
                }
                if (refs.isEmpty()) {
                    spinner.setVisibility(View.GONE);
                    statusView.setVisibility(View.GONE);
                    render();
                    return;
                }
                TigiArticleMedia.loadMessages(currentAccount, refs, found -> {
                    if (destroyed) {
                        return;
                    }
                    linked.putAll(found);
                    spinner.setVisibility(View.GONE);
                    statusView.setVisibility(View.GONE);
                    render();
                });
            });
        });
    }

    /* layout */

    private void render() {
        if (column == null || meta == null || blocks == null) {
            return;
        }
        if (playing != null) {
            playing.stopPlayback();
            playing = null;
        }
        column.removeAllViews();
        final Context context = getParentActivity();
        final float s = scale();
        final int ink = Theme.getColor(Theme.key_windowBackgroundWhiteBlackText);
        final int gray = Theme.getColor(Theme.key_windowBackgroundWhiteGrayText);

        final int minutes = meta.minutes > 0 ? meta.minutes : TigiArticle.minutesFor(meta.words);
        // The cover on top, unless the same picture opens the text (or it was made from a sticker, GIF or video below)
        boolean coverInText = "media/cover.jpg".equals(meta.cover);
        if (!coverInText) {
            for (TigiArticle.Block block : blocks) {
                if (meta.cover != null && meta.cover.equals(block.path)) {
                    coverInText = true;
                    break;
                }
            }
        }
        final View cover = !TextUtils.isEmpty(meta.cover) && !coverInText ? mediaView(context, meta.cover, false) : null;
        if (cover != null) {
            final FrameLayout hero = new FrameLayout(context);
            hero.addView(cover, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
            final TextView tag = new TextView(context);
            tag.setText(LocaleController.getString(R.string.NilakArticleLabel) + " · " + LocaleController.formatString(R.string.NilakReadMinutes, minutes));
            tag.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
            tag.setTypeface(TigiStyle.displayBold());
            tag.setTextColor(TigiStyle.accent());
            tag.setPadding(dp(11), dp(5), dp(11), dp(5));
            tag.setBackground(Theme.createRoundRectDrawable(dp(14), 0xF0FFFFFF));
            hero.addView(tag, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP | (LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT), 12, 12, 12, 0));
            column.addView(hero, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 4, 0, 0));
        }

        // The article itself on a white card over the cover, like the rest of Nilak
        final LinearLayout card = pageCard(context);
        card.setPadding(dp(CARD_PADDING), dp(22), dp(CARD_PADDING), dp(CARD_PADDING));
        column.addView(card, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, cover != null ? -COVER_OVERLAP : 4, 0, 0));
        final TextView title = new TextView(context);
        title.setText(meta.title);
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 27 * s);
        title.setTypeface(TigiStyle.displayExtraBold());
        title.setTextColor(headingInk());
        title.setLineSpacing(dp(2), 1f);
        androidx.core.view.ViewCompat.setAccessibilityHeading(title, true);
        card.addView(title, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        card.addView(authorRow(context, minutes, ink, gray), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 14, 0, 14));
        card.addView(divider(context), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1, 0, 0, 0, 16));
        if (!TextUtils.isEmpty(meta.subtitle)) {
            final TextView subtitle = text(context, meta.subtitle, 18 * s, gray);
            card.addView(subtitle, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, BLOCK_GAP));
        }
        for (TigiArticle.Block block : blocks) {
            final View view = blockView(context, block, s, ink, gray);
            if (view != null) {
                card.addView(view, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, BLOCK_GAP));
            }
        }

        if (message != null) {
            endCard = pageCard(context);
            endCard.setPadding(dp(16), dp(14), dp(16), dp(10));
            column.addView(endCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 14, 0, 0));
            bindEndCard();
            moreFrom = new LinearLayout(context);
            moreFrom.setOrientation(LinearLayout.VERTICAL);
            column.addView(moreFrom, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 22, 0, 0));
            loadMoreFrom();
        }
        scroll.post(this::updateProgress);
        if (!restored && message != null) {
            // back where the reader stopped last time ("Continue reading")
            restored = true;
            final float at = TigiReadingProgress.fraction(currentAccount, message);
            if (at > 0.03f && at < 0.97f) {
                scroll.post(() -> scroll.post(() -> {
                    if (scroll == null || column == null) {
                        return;
                    }
                    final int range = column.getHeight() - scroll.getHeight();
                    if (range > 0) {
                        scroll.scrollTo(0, (int) (range * at));
                    }
                }));
            }
        }
    }

    private boolean restored;

    private float readFraction() {
        if (scroll == null || column == null) {
            return 0;
        }
        final int range = column.getHeight() - scroll.getHeight();
        return range <= 0 ? 1f : Math.max(0f, Math.min(1f, scroll.getScrollY() / (float) range));
    }

    private View blockView(Context context, TigiArticle.Block block, float s, int ink, int gray) {
        switch (block.type) {
            case TigiArticle.BLOCK_HEADING: {
                // A heading with a short lilac bar in front, so the parts of an article stand out
                final TextView view = text(context, block.text, (block.level == 1 ? 23 : block.level == 2 ? 21 : 18) * s, headingInk());
                view.setTypeface(TigiStyle.displayExtraBold());
                view.setLineSpacing(0, 1.25f);
                androidx.core.view.ViewCompat.setAccessibilityHeading(view, true);
                final LinearLayout row = new LinearLayout(context);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(0, dp(8), 0, 0);
                final View bar = new View(context);
                bar.setBackground(Theme.createRoundRectDrawable(dp(2), TigiStyle.accent()));
                row.addView(bar, LayoutHelper.createLinear(4, LayoutHelper.MATCH_PARENT, 0, 3, 0, 3));
                row.addView(view, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 10, 0, 0, 0));
                return row;
            }
            case TigiArticle.BLOCK_PARAGRAPH: {
                final String mention = org.nilak.writer.WriterMentions.onlyMention(block.text);
                if (mention != null) {
                    return mentionCard(context, mention);
                }
                final int emoji = org.nilak.writer.WriterMedia.emojiOnlyCount(block.text);
                return text(context, block.text, (emoji > 0 ? org.nilak.writer.WriterMedia.emojiSize(emoji) : 17) * s, ink);
            }
            case TigiArticle.BLOCK_QUOTE: {
                // A pull quote: a lilac bar and a soft tint
                final LinearLayout box = new LinearLayout(context);
                box.setOrientation(LinearLayout.HORIZONTAL);
                box.setBackground(Theme.createRoundRectDrawable(dp(14), Theme.multAlpha(TigiStyle.accent(), Theme.isCurrentThemeDark() ? 0.16f : 0.07f)));
                final View bar = new View(context);
                bar.setBackground(Theme.createRoundRectDrawable(dp(2), TigiStyle.accent()));
                box.addView(bar, LayoutHelper.createLinear(4, LayoutHelper.MATCH_PARENT));
                final TextView view = text(context, block.text, 19 * s, Theme.isCurrentThemeDark() ? 0xFFCDBEEA : 0xFF4A3A66);
                view.setTypeface(Typeface.create(Typeface.SERIF, Typeface.ITALIC));
                view.setLineSpacing(0, 1.4f);
                box.addView(view, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 16, 12, 16, 12));
                return box;
            }
            case TigiArticle.BLOCK_CALLOUT: {
                // a note: an accent bar, an icon and a label, the text under it, on a soft tint
                final int color = "WARNING".equals(block.kind) ? 0xFFE0A030 : "IMPORTANT".equals(block.kind) ? 0xFFF0446B : "TIP".equals(block.kind) ? 0xFF22C55E : TigiStyle.accent();
                final String icon = "WARNING".equals(block.kind) ? "⚠️" : "IMPORTANT".equals(block.kind) ? "❗" : "TIP".equals(block.kind) ? "✅" : "💡";
                final LinearLayout row = new LinearLayout(context);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setBackground(Theme.createRoundRectDrawable(dp(16), Theme.multAlpha(color, Theme.isCurrentThemeDark() ? 0.16f : 0.09f)));
                final View bar = new View(context);
                bar.setBackground(Theme.createRoundRectDrawable(dp(2), color));
                row.addView(bar, LayoutHelper.createLinear(4, LayoutHelper.MATCH_PARENT, 0, 12, 0, 12));
                final LinearLayout box = new LinearLayout(context);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setPadding(dp(14), dp(12), dp(16), dp(14));
                final TextView label = new TextView(context);
                label.setText(nativeText(icon + "  " + LocaleController.getString("WARNING".equals(block.kind) ? R.string.NilakCalloutWarning
                    : "IMPORTANT".equals(block.kind) ? R.string.NilakCalloutImportant : "TIP".equals(block.kind) ? R.string.NilakCalloutTip : R.string.NilakCalloutNote), label.getPaint()));
                label.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
                label.setTypeface(TigiStyle.displayExtraBold());
                label.setTextColor(color);
                box.addView(label);
                box.addView(text(context, block.text, 16 * s, ink), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 0));
                row.addView(box, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
                return row;
            }
            case TigiArticle.BLOCK_BULLETS:
            case TigiArticle.BLOCK_NUMBERS: {
                final LinearLayout list = new LinearLayout(context);
                list.setOrientation(LinearLayout.VERTICAL);
                for (int i = 0; i < block.items.size(); i++) {
                    final LinearLayout row = new LinearLayout(context);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    final TextView marker = text(context, block.type == TigiArticle.BLOCK_BULLETS ? "•" : (i + 1) + ".", 17 * s, TigiStyle.accent());
                    marker.setTypeface(TigiStyle.displayBold());
                    row.addView(marker, LayoutHelper.createLinear(28, LayoutHelper.WRAP_CONTENT));
                    row.addView(text(context, block.items.get(i), 17 * s, ink), LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
                    list.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, i == 0 ? 0 : 6, 0, 0));
                }
                return list;
            }
            case TigiArticle.BLOCK_DIVIDER: {
                // a small lilac sprig between two fading hairlines
                final LinearLayout row = new LinearLayout(context);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER);
                row.setPadding(0, dp(8), 0, dp(8));
                final View left = new View(context);
                left.setBackground(new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0x00A374E6, 0x99A374E6}));
                row.addView(left, LayoutHelper.createLinear(90, 1, Gravity.CENTER_VERTICAL, 0, 0, 8, 0));
                final ImageView sprig = new ImageView(context);
                sprig.setImageResource(R.drawable.nilak_lilac_sprig);
                sprig.setScaleType(ImageView.ScaleType.FIT_CENTER);
                sprig.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                sprig.setAlpha(Theme.isCurrentThemeDark() ? 0.75f : 1f);
                row.addView(sprig, LayoutHelper.createLinear(30, 30));
                final View right = new View(context);
                right.setBackground(new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0x99A374E6, 0x00A374E6}));
                row.addView(right, LayoutHelper.createLinear(90, 1, Gravity.CENTER_VERTICAL, 8, 0, 0, 0));
                return row;
            }
            case TigiArticle.BLOCK_CODE: {
                // code on a dark card, the way developers read it: a header with Copy, lines that scroll sideways
                final LinearLayout card = new LinearLayout(context);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setBackground(Theme.createRoundRectDrawable(dp(14), 0xFF1E1A26));
                final LinearLayout header = new LinearLayout(context);
                header.setOrientation(LinearLayout.HORIZONTAL);
                header.setGravity(Gravity.CENTER_VERTICAL);
                header.setPadding(dp(14), dp(8), dp(6), 0);
                final TextView kind = new TextView(context);
                final String language = org.nilak.writer.WriterCode.effective(block.path, block.text);
                final String languageName = org.nilak.writer.WriterCode.name(language);
                kind.setText("</>  " + (languageName != null ? languageName : LocaleController.getString(R.string.NilakWriterCode)));
                kind.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
                kind.setTypeface(TigiStyle.displayBold());
                kind.setTextColor(0xFFB9A6E0);
                header.addView(kind, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
                final TextView copy = new TextView(context);
                copy.setText(LocaleController.getString(R.string.Copy));
                copy.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
                copy.setTypeface(TigiStyle.displayBold());
                copy.setTextColor(0xFFE9E3F5);
                copy.setGravity(Gravity.CENTER);
                copy.setPadding(dp(10), 0, dp(10), 0);
                copy.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(10), 0x22FFFFFF, 0x44FFFFFF));
                final CharSequence code = block.text;
                copy.setOnClickListener(v -> {
                    AndroidUtilities.addToClipboard(code);
                    org.telegram.ui.Components.BulletinFactory.of(this).createCopyBulletin(LocaleController.getString(R.string.TextCopied)).show();
                });
                header.addView(copy, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 28));
                card.addView(header, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
                final HorizontalScrollView box = new HorizontalScrollView(context);
                box.setHorizontalScrollBarEnabled(false);
                final TextView view = new TextView(context);
                view.setText(code);
                view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f * s);
                view.setTypeface(Typeface.MONOSPACE);
                view.setTextColor(0xFFE9E3F5);
                view.setLineSpacing(0, 1.35f);
                view.setPadding(dp(14), dp(8), dp(14), dp(14));
                view.setTextIsSelectable(true);
                // Syntax colours made for the dark card, applied once Telegram's highlighter answers
                final android.text.SpannableString colored = new android.text.SpannableString(block.text != null ? block.text.toString() : "");
                view.setText(colored, TextView.BufferType.SPANNABLE);
                org.nilak.writer.WriterCode.highlight((android.text.Spannable) view.getText(), language, view::invalidate);
                box.addView(view);
                card.addView(box, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
                return card;
            }
            case TigiArticle.BLOCK_IMAGE:
            case TigiArticle.BLOCK_VIDEO: {
                final View media = mediaView(context, block.path, block.type == TigiArticle.BLOCK_VIDEO);
                if (media == null) {
                    return null;
                }
                final LinearLayout box = new LinearLayout(context);
                box.setOrientation(LinearLayout.VERTICAL);
                box.addView(media, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
                if (!org.nilak.writer.WriterPoll.isRef(block.path)) {
                    addCaption(context, box, block.caption, gray);
                }
                return box;
            }
            case TigiArticle.BLOCK_QUIZ:
                return org.nilak.writer.WriterQuiz.readerView(context, block.text != null ? block.text.toString() : "", block.items, block.level,
                    block.caption, ink, gray);
            case TigiArticle.BLOCK_TABLE: {
                // a real table: a tinted header, soft stripes, a thin border; wide tables scroll sideways
                final boolean darkTheme = Theme.isCurrentThemeDark();
                final int border = darkTheme ? 0xFF3A3346 : 0xFFE6DCF4;
                final android.graphics.drawable.GradientDrawable frame = new android.graphics.drawable.GradientDrawable();
                frame.setCornerRadius(dp(14));
                frame.setColor(darkTheme ? 0xFF1B1820 : 0xFFFFFFFF);
                frame.setStroke(Math.max(1, dp(1)), border);
                final HorizontalScrollView box = new HorizontalScrollView(context);
                box.setHorizontalScrollBarEnabled(false);
                box.setBackground(frame);
                box.setClipToOutline(true);
                box.setOutlineProvider(new android.view.ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, android.graphics.Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(14));
                    }
                });
                final android.widget.TableLayout table = new android.widget.TableLayout(context);
                table.setStretchAllColumns(true);
                int columns = 0;
                for (ArrayList<CharSequence> cells : block.rows) {
                    columns = Math.max(columns, cells.size());
                }
                for (int r = 0; r < block.rows.size(); r++) {
                    final android.widget.TableRow row = new android.widget.TableRow(context);
                    if (r == 0) {
                        row.setBackgroundColor(Theme.multAlpha(TigiStyle.accent(), darkTheme ? 0.22f : 0.10f));
                    } else if (r % 2 == 0) {
                        row.setBackgroundColor(darkTheme ? 0x0CFFFFFF : 0xFFFAF7FE);
                    }
                    final ArrayList<CharSequence> cells = block.rows.get(r);
                    for (int c = 0; c < columns; c++) {
                        final TextView view = text(context, c < cells.size() ? cells.get(c) : "", (r == 0 ? 14 : 15) * s, r == 0 ? TigiStyle.accent() : ink);
                        view.setPadding(dp(14), dp(10), dp(14), dp(10));
                        view.setMinWidth(dp(72));
                        if (r == 0) {
                            view.setTypeface(TigiStyle.displayBold());
                        }
                        row.addView(view);
                    }
                    if (r >= 1) {
                        final View rule = new View(context);
                        rule.setBackgroundColor(border);
                        table.addView(rule, new android.widget.TableLayout.LayoutParams(android.widget.TableLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1) / 2)));
                    }
                    table.addView(row);
                }
                box.addView(table, new android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT));
                box.setFillViewport(true);
                return box;
            }
            case TigiArticle.BLOCK_LINK: {
                // a link as a card: a round icon with the site's letter, the site, the address, an arrow
                final LinearLayout card = new LinearLayout(context);
                card.setOrientation(LinearLayout.HORIZONTAL);
                card.setGravity(Gravity.CENTER_VERTICAL);
                card.setPadding(dp(12), dp(12), dp(14), dp(12));
                final android.graphics.drawable.GradientDrawable frame = new android.graphics.drawable.GradientDrawable();
                frame.setCornerRadius(dp(16));
                frame.setColor(Theme.isCurrentThemeDark() ? 0xFF1B1820 : 0xFFFFFFFF);
                frame.setStroke(Math.max(1, dp(1)), Theme.isCurrentThemeDark() ? 0xFF3A3346 : 0xFFE6DCF4);
                card.setBackground(frame);
                String host = block.url;
                try {
                    host = Uri.parse(block.url).getHost();
                    if (host != null && host.startsWith("www.")) {
                        host = host.substring(4);
                    }
                } catch (Exception ignore) {
                }
                if (host == null) {
                    host = block.url;
                }
                final TextView letter = new TextView(context);
                letter.setText(host.isEmpty() ? "↗" : host.substring(0, 1).toUpperCase(java.util.Locale.ROOT));
                letter.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
                letter.setTypeface(TigiStyle.displayExtraBold());
                letter.setTextColor(0xFFFFFFFF);
                letter.setGravity(Gravity.CENTER);
                letter.setBackground(TigiStyle.primaryPill(21));
                card.addView(letter, LayoutHelper.createLinear(42, 42));
                final LinearLayout texts = new LinearLayout(context);
                texts.setOrientation(LinearLayout.VERTICAL);
                final TextView name = text(context, host, 15, ink);
                name.setTypeface(TigiStyle.displayBold());
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.END);
                texts.addView(name);
                final TextView url = text(context, block.url, 13, gray);
                url.setSingleLine(true);
                url.setEllipsize(TextUtils.TruncateAt.END);
                texts.addView(url);
                card.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 12, 0, 8, 0));
                final TextView arrow = text(context, "↗", 18, TigiStyle.accent());
                card.addView(arrow);
                card.setOnClickListener(v -> Browser.openUrl(getParentActivity(), block.url));
                return card;
            }
        }
        return null;
    }

    /**
     * A photo or video from its reference: a Telegram post link (loaded and cached by Telegram, photos sharpen as
     * they load, videos stream), a web image link, or a file inside the package (older articles, previews).
     */
    private View mediaView(Context context, String ref, boolean videoHint) {
        if (TextUtils.isEmpty(ref)) {
            return null;
        }
        if (org.nilak.writer.WriterPoll.isRef(ref)) {
            return org.nilak.writer.WriterPoll.readerView(this, ref, "", Theme.getColor(Theme.key_windowBackgroundWhiteBlackText), Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        }
        if (org.nilak.writer.WriterMedia.isDocRef(ref)) {
            return telegramDocumentView(context, org.nilak.writer.WriterMedia.decode(ref));
        }
        if (TigiArticleMedia.isTelegramRef(ref)) {
            final MessageObject media = linked.get(TigiArticleMedia.key(ref));
            if (media == null) {
                return null;
            }
            return telegramMediaView(context, media);
        }
        if (TigiArticleMedia.isWebImage(ref)) {
            final org.telegram.ui.Components.BackupImageView image = new org.telegram.ui.Components.BackupImageView(context);
            image.setRoundRadius(dp(12));
            image.setBackground(Theme.createRoundRectDrawable(dp(12), Theme.getColor(Theme.key_windowBackgroundGray)));
            image.setImage(ref, null, null);
            final FrameLayout box = new FrameLayout(context);
            box.addView(image, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 220));
            return box;
        }
        final File file = new File(articleDir, ref);
        if (!file.getAbsolutePath().startsWith(articleDir.getAbsolutePath()) || !file.exists()) {
            return null;
        }
        return videoHint || TigiArticle.isVideoPath(ref) ? videoView(context, file) : imageView(context, file, false);
    }

    /** A Telegram sticker (centred, animated) or GIF (full width, playing) saved in the article by the Writer. */
    /** Title and headings: deep lilac ink. */
    private static int headingInk() {
        return Theme.isCurrentThemeDark() ? 0xFFD9C6FA : 0xFF3D1F72;
    }

    /** "@name" alone on a line: the person's or channel's photo, name and what it is, opening their profile */
    private View mentionCard(Context context, String username) {
        final LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        final android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
        shape.setCornerRadius(dp(16));
        shape.setColor(Theme.isCurrentThemeDark() ? 0xFF1B1820 : 0xFFFFFFFF);
        shape.setStroke(dp(1), Theme.isCurrentThemeDark() ? 0xFF3A3346 : 0xFFE3D9F2);
        card.setBackground(shape);
        final org.telegram.ui.Components.BackupImageView avatar = new org.telegram.ui.Components.BackupImageView(context);
        avatar.setRoundRadius(dp(MENTION_AVATAR / 2f));
        final LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        final TextView name = new TextView(context);
        name.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f);
        name.setTypeface(TigiStyle.displayBold());
        name.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        final TextView sub = new TextView(context);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        sub.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(name);
        texts.addView(sub);
        final TextView open = new TextView(context);
        open.setText(LocaleController.getString(R.string.NilakMentionOpen));
        open.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        open.setTypeface(TigiStyle.displayBold());
        open.setTextColor(0xFFFFFFFF);
        open.setGravity(Gravity.CENTER);
        open.setPadding(dp(14), 0, dp(14), 0);
        open.setBackground(TigiStyle.primaryPill(16));
        open.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (LocaleController.isRTL) {
            name.setGravity(Gravity.RIGHT);
            sub.setGravity(Gravity.RIGHT);
            card.addView(open, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 32));
            card.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 10, 0, 12, 0));
            card.addView(avatar, LayoutHelper.createLinear(MENTION_AVATAR, MENTION_AVATAR));
        } else {
            card.addView(avatar, LayoutHelper.createLinear(MENTION_AVATAR, MENTION_AVATAR));
            card.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 12, 0, 10, 0));
            card.addView(open, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 32));
        }
        final Runnable bind = () -> {
            final org.telegram.tgnet.TLObject peer = getMessagesController().getUserOrChat(username);
            final org.telegram.ui.Components.AvatarDrawable placeholder = new org.telegram.ui.Components.AvatarDrawable();
            if (peer != null) {
                placeholder.setInfo(currentAccount, peer);
                avatar.setForUserOrChat(peer, placeholder);
            } else {
                placeholder.setInfo(0, username, null);
                avatar.setImageDrawable(placeholder);
            }
            name.setText(org.nilak.writer.WriterMentions.title(peer, username));
            sub.setText(org.nilak.writer.WriterMentions.subtitle(peer, username));
            card.setContentDescription(name.getText() + ", " + sub.getText());
        };
        org.nilak.writer.WriterMentions.peer(currentAccount, username, () -> {
            if (!destroyed) {
                bind.run();
            }
        });
        bind.run();
        card.setOnClickListener(v -> {
            final long dialogId = org.nilak.writer.WriterMentions.dialogId(getMessagesController().getUserOrChat(username));
            if (dialogId != 0) {
                TigiNavigation.openProfile(this, dialogId);
            } else {
                Browser.openUrl(getParentActivity(), "https://t.me/" + username);
            }
        });
        return card;
    }

    private static final int MENTION_AVATAR = 44;

    private View telegramDocumentView(Context context, TLRPC.Document document) {
        if (document == null) {
            return null;
        }
        final org.telegram.ui.Components.BackupImageView image = new org.telegram.ui.Components.BackupImageView(context);
        final FrameLayout box = new FrameLayout(context);
        if (org.nilak.writer.WriterMedia.isSticker(document)) {
            image.setAspectFit(true);
            image.setRoundRadius(dp(MEDIA_RADIUS));
            final int side = org.nilak.writer.WriterMedia.stickerSize(CONTENT_MARGINS);
            box.addView(image, new FrameLayout.LayoutParams(side, side, Gravity.CENTER));
            box.setContentDescription(LocaleController.getString(R.string.AttachSticker));
            org.nilak.writer.WriterMedia.bind(image.getImageReceiver(), document);
            final LinearLayout wrapper = new LinearLayout(context);
            wrapper.setGravity(Gravity.CENTER_HORIZONTAL);
            wrapper.addView(box, new LinearLayout.LayoutParams(side, side));
            return wrapper;
        }
        final int width = AndroidUtilities.displaySize.x - dp(CONTENT_MARGINS);
        final int height = Math.max(dp(120), Math.min(dp(480), Math.round(width / org.nilak.writer.WriterMedia.aspect(document))));
        image.setRoundRadius(dp(12));
        box.setBackground(Theme.createRoundRectDrawable(dp(12), Theme.getColor(Theme.key_windowBackgroundGray)));
        box.addView(image, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        box.setContentDescription(LocaleController.getString(R.string.AttachGif));
        org.nilak.writer.WriterMedia.bind(image.getImageReceiver(), document);
        final TextView gifLabel = new TextView(context);
        gifLabel.setText("GIF");
        gifLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        gifLabel.setTypeface(TigiStyle.displayBold());
        gifLabel.setTextColor(0xFFFFFFFF);
        gifLabel.setPadding(dp(7), dp(2), dp(7), dp(2));
        gifLabel.setBackground(Theme.createRoundRectDrawable(dp(8), 0x99140A28));
        gifLabel.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        box.addView(gifLabel, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP | Gravity.LEFT, 10, 10, 0, 0));
        final LinearLayout wrapper = new LinearLayout(context);
        wrapper.addView(box, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height));
        return wrapper;
    }

    private View telegramMediaView(Context context, MessageObject media) {
        final int width = AndroidUtilities.displaySize.x - dp(CONTENT_MARGINS);
        int w = 0, h = 0;
        if (media.photoThumbs != null && !media.photoThumbs.isEmpty()) {
            final TLRPC.PhotoSize biggest = org.telegram.messenger.FileLoader.getClosestPhotoSizeWithSize(media.photoThumbs, AndroidUtilities.getPhotoSize());
            if (biggest != null) {
                w = biggest.w;
                h = biggest.h;
            }
        }
        final int height = w > 0 && h > 0 ? Math.max(dp(120), Math.min(dp(520), Math.round(width * h / (float) w))) : dp(220);
        final FrameLayout box = new FrameLayout(context);
        box.setBackground(Theme.createRoundRectDrawable(dp(12), Theme.getColor(Theme.key_windowBackgroundGray)));
        box.setClipToOutline(true);
        box.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(12));
            }
        });
        final org.telegram.ui.Components.BackupImageView image = new org.telegram.ui.Components.BackupImageView(context);
        final TLRPC.PhotoSize size = org.telegram.messenger.FileLoader.getClosestPhotoSizeWithSize(media.photoThumbs, AndroidUtilities.getPhotoSize());
        final TLRPC.PhotoSize thumb = org.telegram.messenger.FileLoader.getClosestPhotoSizeWithSize(media.photoThumbs, 40);
        image.getImageReceiver().setImage(
            org.telegram.messenger.ImageLocation.getForObject(size, media.photoThumbsObject), "800_800",
            org.telegram.messenger.ImageLocation.getForObject(thumb, media.photoThumbsObject), "40_40_b",
            0, null, media, 0);
        box.addView(image, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        if (media.isVideo()) {
            final ImageView play = new ImageView(context);
            play.setImageResource(R.drawable.tigi_play_big);
            play.setScaleType(ImageView.ScaleType.CENTER);
            box.addView(play, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
            box.setContentDescription(LocaleController.getString(R.string.AttachVideo));
            box.setOnClickListener(v -> {
                if (inlinePlayer == null) {
                    inlinePlayer = new TigiInlinePlayer(currentAccount);
                    inlinePlayer.setLooping(false);
                }
                play.setVisibility(View.GONE);
                inlinePlayer.play(box, media, (msg, rendering, failed) -> {
                    if (failed) {
                        play.setVisibility(View.VISIBLE);
                    }
                });
            });
        } else {
            box.setContentDescription(LocaleController.getString(R.string.AttachPhoto));
        }
        final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height);
        box.setLayoutParams(params);
        final LinearLayout wrapper = new LinearLayout(context);
        wrapper.addView(box, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height));
        return wrapper;
    }

    /**
     * Text the way Telegram draws it: emoji as Telegram's emoji images, custom emoji animated, links tappable
     * (opened in Nilak's browser or Instant View).
     */
    private TextView text(Context context, CharSequence value, float sizeDp, int color) {
        final org.telegram.ui.Components.LinkSpanDrawable.LinksTextView view = new org.telegram.ui.Components.LinkSpanDrawable.LinksTextView(context);
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeDp);
        view.setTextColor(color);
        view.setLinkTextColor(TigiStyle.accent());
        view.setLineSpacing(0, 1.5f);
        view.setOnLinkPressListener(span -> {
            if (span instanceof android.text.style.URLSpan) {
                Browser.openUrl(getParentActivity(), ((android.text.style.URLSpan) span).getURL());
            } else {
                span.onClick(view);
            }
        });
        view.setText(nativeText(value, view.getPaint()));
        return view;
    }

    private static CharSequence nativeText(CharSequence value, android.text.TextPaint paint) {
        if (value == null) {
            return "";
        }
        final android.text.SpannableStringBuilder out = new android.text.SpannableStringBuilder(value);
        final Paint.FontMetricsInt metrics = paint.getFontMetricsInt();
        org.telegram.messenger.Emoji.replaceEmoji(out, metrics, false);
        final int size = Math.round(paint.getTextSize() * 1.2f);
        for (org.telegram.ui.Components.AnimatedEmojiSpan span : out.getSpans(0, out.length(), org.telegram.ui.Components.AnimatedEmojiSpan.class)) {
            span.setSize(size);
            // the animated emoji draws itself; no static emoji image under it
            final int start = out.getSpanStart(span);
            final int end = out.getSpanEnd(span);
            for (org.telegram.messenger.Emoji.EmojiSpan emoji : out.getSpans(start, end, org.telegram.messenger.Emoji.EmojiSpan.class)) {
                out.removeSpan(emoji);
            }
        }
        return out;
    }

    private void addCaption(Context context, LinearLayout box, String caption, int gray) {
        if (TextUtils.isEmpty(caption)) {
            return;
        }
        final TextView view = text(context, TigiArticle.inline(caption), 13, gray);
        view.setGravity(Gravity.CENTER);
        box.addView(view, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 0));
    }

    private View divider(Context context) {
        final View view = new View(context);
        view.setBackgroundColor(Theme.getColor(Theme.key_divider));
        return view;
    }

    /** A photo scaled to the column width, decoded off the main thread. */
    private ImageView imageView(Context context, File file, boolean cover) {
        final ImageView image = new ImageView(context);
        image.setAdjustViewBounds(true);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setBackground(Theme.createRoundRectDrawable(dp(12), Theme.getColor(Theme.key_windowBackgroundGray)));
        image.setMinimumHeight(dp(cover ? 180 : 120));
        image.setClipToOutline(true);
        image.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(12));
            }
        });
        final int target = AndroidUtilities.displaySize.x;
        Utilities.globalQueue.postRunnable(() -> {
            Bitmap bitmap = null;
            try {
                final BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
                int sample = 1;
                while (bounds.outWidth / (sample * 2) >= target) {
                    sample *= 2;
                }
                final BitmapFactory.Options options = new BitmapFactory.Options();
                options.inSampleSize = sample;
                bitmap = BitmapFactory.decodeFile(file.getAbsolutePath(), options);
            } catch (Throwable e) {
                FileLog.e(e);
            }
            final Bitmap result = bitmap;
            AndroidUtilities.runOnUIThread(() -> {
                if (!destroyed && result != null) {
                    image.setMinimumHeight(0);
                    image.setImageBitmap(result);
                }
            });
        });
        return image;
    }

    /** A video: its first frame with a play mark; tapping plays it in place with the system controls. */
    private View videoView(Context context, File file) {
        final FrameLayout box = new FrameLayout(context);
        box.setBackground(Theme.createRoundRectDrawable(dp(12), 0xFF000000));
        final ImageView poster = new ImageView(context);
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        box.addView(poster, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 220));
        final ImageView play = new ImageView(context);
        play.setImageResource(R.drawable.tigi_play_big);
        play.setScaleType(ImageView.ScaleType.CENTER);
        box.addView(play, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 220));
        box.setContentDescription(LocaleController.getString(R.string.AttachVideo));
        Utilities.globalQueue.postRunnable(() -> {
            Bitmap frame = null;
            try {
                frame = ThumbnailUtils.createVideoThumbnail(file.getAbsolutePath(), MediaStore.Images.Thumbnails.MINI_KIND);
            } catch (Throwable e) {
                FileLog.e(e);
            }
            final Bitmap result = frame;
            AndroidUtilities.runOnUIThread(() -> {
                if (!destroyed && result != null) {
                    poster.setImageBitmap(result);
                }
            });
        });
        box.setOnClickListener(v -> {
            if (playing != null) {
                playing.stopPlayback();
            }
            box.removeAllViews();
            box.setOnClickListener(null);
            final VideoView video = new VideoView(context);
            final MediaController controls = new MediaController(context);
            controls.setAnchorView(video);
            video.setMediaController(controls);
            video.setVideoPath(file.getAbsolutePath());
            video.setOnPreparedListener(mp -> video.start());
            box.addView(video, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 220, Gravity.CENTER));
            playing = video;
        });
        return box;
    }

    private void updateProgress() {
        if (scroll == null || column == null || progressBar == null) {
            return;
        }
        final int range = column.getHeight() - scroll.getHeight();
        progressBar.setScaleX(range <= 0 ? 1f : Math.max(0f, Math.min(1f, scroll.getScrollY() / (float) range)));
    }

    private LinearLayout pageCard(Context context) {
        final LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Theme.createRoundRectDrawable(dp(CARD_RADIUS), TigiLilac.on() ? TigiLilac.card() : Theme.getColor(Theme.key_windowBackgroundWhite)));
        card.setElevation(dp(1));
        return card;
    }

    /** The author's photo and name, the date and reading time, and Follow for a channel the reader is not in */
    private View authorRow(Context context, int minutes, int ink, int gray) {
        final TLObject peer = author();
        final LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        final org.telegram.ui.Components.BackupImageView avatar = new org.telegram.ui.Components.BackupImageView(context);
        avatar.setRoundRadius(dp(AUTHOR_AVATAR / 2f));
        final org.telegram.ui.Components.AvatarDrawable placeholder = new org.telegram.ui.Components.AvatarDrawable();
        final String name;
        if (peer instanceof TLRPC.User) {
            name = UserObject.getUserName((TLRPC.User) peer);
        } else if (peer instanceof TLRPC.Chat) {
            name = ((TLRPC.Chat) peer).title;
        } else {
            name = meta.author;
        }
        if (peer != null) {
            placeholder.setInfo(currentAccount, peer);
            avatar.setForUserOrChat(peer, placeholder);
        } else {
            placeholder.setInfo(0, name, null);
            avatar.setImageDrawable(placeholder);
        }
        row.addView(avatar, LayoutHelper.createLinear(AUTHOR_AVATAR, AUTHOR_AVATAR));
        final LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        final TextView nameView = new TextView(context);
        nameView.setText(name);
        nameView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f);
        nameView.setTypeface(TigiStyle.displayBold());
        nameView.setTextColor(ink);
        nameView.setSingleLine(true);
        nameView.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(nameView);
        final TextView when = new TextView(context);
        final String reading = LocaleController.formatString(R.string.NilakReadMinutes, minutes);
        when.setText(message != null ? LocaleController.formatDateAudio(message.messageOwner.date, true) + " · " + reading : reading);
        when.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        when.setTextColor(gray);
        when.setSingleLine(true);
        when.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(when, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));
        row.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 12, 0, 8, 0));
        final long peerId = peer instanceof TLRPC.User ? ((TLRPC.User) peer).id : peer instanceof TLRPC.Chat ? -((TLRPC.Chat) peer).id : 0;
        if (message != null && peerId != 0) {
            row.setOnClickListener(v -> TigiNavigation.openProfile(this, peerId));
        }
        if (message != null && chat != null && ChatObject.isChannelAndNotMegaGroup(chat) && ChatObject.isNotInChat(chat)) {
            final TextView follow = new TextView(context);
            follow.setText(LocaleController.getString(R.string.TigiProfileFollow));
            follow.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
            follow.setTypeface(TigiStyle.displayBold());
            follow.setTextColor(0xFFFFFFFF);
            follow.setGravity(Gravity.CENTER);
            follow.setPadding(dp(16), 0, dp(16), 0);
            follow.setBackground(TigiStyle.primaryPill(17));
            follow.setOnClickListener(v -> {
                follow.setEnabled(false);
                getMessagesController().addUserToChat(chat.id, getUserConfig().getCurrentUser(), 0, null, this, true, () -> {
                    follow.setText(LocaleController.getString(R.string.NilakFollowing));
                    follow.setTextColor(TigiStyle.accent());
                    follow.setBackground(Theme.createRoundRectDrawable(dp(17), Theme.multAlpha(TigiStyle.accent(), 0.12f)));
                }, err -> {
                    follow.setEnabled(true);
                    return true;
                });
            });
            row.addView(follow, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 34));
        }
        return row;
    }

    /** Who wrote it: the channel, or the person who posted it in a group or private chat (yourself in a preview) */
    private TLObject author() {
        if (message == null) {
            return getUserConfig().getCurrentUser();
        }
        if (chat != null && ChatObject.isChannelAndNotMegaGroup(chat)) {
            return chat;
        }
        final long fromId = message.getFromChatId();
        if (fromId > 0) {
            return getMessagesController().getUser(fromId);
        }
        return fromId < 0 ? getMessagesController().getChat(-fromId) : chat;
    }

    /** The reactions so far (a tap adds or takes back yours), then React, Comment, Share and Copy link */
    private void bindEndCard() {
        final Context context = getParentActivity();
        if (endCard == null || context == null || message == null) {
            return;
        }
        endCard.removeAllViews();
        final int ink = Theme.getColor(Theme.key_windowBackgroundWhiteBlackText);
        final TLRPC.TL_messageReactions reactions = message.messageOwner.reactions;
        if (reactions != null && !reactions.results.isEmpty()) {
            final HorizontalScrollView strip = new HorizontalScrollView(context);
            strip.setHorizontalScrollBarEnabled(false);
            final LinearLayout chips = new LinearLayout(context);
            chips.setOrientation(LinearLayout.HORIZONTAL);
            for (TLRPC.ReactionCount count : reactions.results) {
                if (!(count.reaction instanceof TLRPC.TL_reactionEmoji)) {
                    continue;
                }
                final ReactionsLayoutInBubble.VisibleReaction reaction = ReactionsLayoutInBubble.VisibleReaction.fromTL(count.reaction);
                final TextView chip = new TextView(context);
                chip.setText(nativeText(reaction.emojicon + "  " + LocaleController.formatShortNumber(count.count, null), chip.getPaint()));
                chip.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
                chip.setTypeface(TigiStyle.displayBold());
                chip.setTextColor(count.chosen ? TigiStyle.accent() : ink);
                chip.setGravity(Gravity.CENTER);
                chip.setPadding(dp(14), 0, dp(14), 0);
                final android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
                shape.setCornerRadius(dp(18));
                shape.setColor(Theme.multAlpha(TigiStyle.accent(), count.chosen ? 0.16f : 0.07f));
                if (count.chosen) {
                    shape.setStroke(Math.max(1, dp(1.5f)), TigiStyle.accent());
                }
                chip.setBackground(shape);
                chip.setOnClickListener(v -> toggleReaction(reaction));
                chips.addView(chip, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 36, 0, 0, 8, 0));
            }
            strip.addView(chips);
            if (chips.getChildCount() > 0) {
                endCard.addView(strip, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 12));
                endCard.addView(divider(context), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1, 0, 0, 0, 6));
            }
        }
        final LinearLayout actions = new LinearLayout(context);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        final ReactionsLayoutInBubble.VisibleReaction heart = ReactionsLayoutInBubble.VisibleReaction.fromEmojicon(HEART);
        final boolean isHearted = isChosen(heart);
        actions.addView(endAction(context, isHearted ? R.drawable.tigi_heart_filled_24 : R.drawable.tigi_heart_outline_24, R.string.TigiLike, v -> toggleReaction(heart)),
            LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        if (chat != null) {
            actions.addView(endAction(context, R.drawable.tigi_comment_24, R.string.Comment, v -> TigiCommentsSheet.openThread(this, chat, message)),
                LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        }
        actions.addView(endAction(context, R.drawable.tigi_share_24, R.string.ShareFile, v -> share()), LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        final String link = TigiShare.publicLink(chat, message);
        if (link != null) {
            actions.addView(endAction(context, R.drawable.msg_link, R.string.CopyLink, v -> {
                AndroidUtilities.addToClipboard(link);
                org.telegram.ui.Components.BulletinFactory.of(this).createCopyLinkBulletin().show();
            }), LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        }
        endCard.addView(actions, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
    }

    private View endAction(Context context, int icon, int label, View.OnClickListener onClick) {
        final LinearLayout item = new LinearLayout(context);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER_HORIZONTAL);
        item.setPadding(0, dp(8), 0, dp(8));
        item.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), Theme.RIPPLE_MASK_ALL));
        final ImageView image = new ImageView(context);
        image.setImageResource(icon);
        image.setScaleType(ImageView.ScaleType.CENTER);
        image.setColorFilter(new android.graphics.PorterDuffColorFilter(TigiStyle.accent(), android.graphics.PorterDuff.Mode.SRC_IN));
        item.addView(image, LayoutHelper.createLinear(28, 28));
        final TextView text = new TextView(context);
        text.setText(LocaleController.getString(label));
        text.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        text.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        text.setSingleLine(true);
        text.setEllipsize(TextUtils.TruncateAt.END);
        item.addView(text, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 4, 0, 0));
        item.setContentDescription(text.getText());
        item.setOnClickListener(onClick);
        return item;
    }

    private boolean isChosen(ReactionsLayoutInBubble.VisibleReaction reaction) {
        for (ReactionsLayoutInBubble.VisibleReaction chosen : message.getChoosenReactions()) {
            if (chosen.equals(reaction) || chosen.emojicon != null && reaction.emojicon != null
                && chosen.emojicon.replace("\uFE0F", "").equals(reaction.emojicon.replace("\uFE0F", ""))) {
                return true;
            }
        }
        return false;
    }

    private void toggleReaction(ReactionsLayoutInBubble.VisibleReaction reaction) {
        if (message == null || message.getId() <= 0) {
            return;
        }
        final boolean isAdded = message.selectReaction(reaction, false, false);
        final ArrayList<ReactionsLayoutInBubble.VisibleReaction> chosen = new ArrayList<>(message.getChoosenReactions());
        getSendMessagesHelper().sendReaction(message, chosen, isAdded ? reaction : null, false, false, this, null, error -> {
            // The server said no (reactions off in this chat, a limit): undo the local change
            message.selectReaction(reaction, false, false);
            if (!destroyed) {
                bindEndCard();
                org.telegram.ui.Components.BulletinFactory.of(this).createSimpleBulletin(R.raw.error, LocaleController.getString(R.string.TigiReactionFailed)).show();
            }
        });
        bindEndCard();
    }

    /** Up to four other Barruu from the same chat (by the same person in groups and private chats) */
    private void loadMoreFrom() {
        final TLRPC.TL_messages_search req = new TLRPC.TL_messages_search();
        req.peer = getMessagesController().getInputPeer(message.getDialogId());
        req.q = "";
        req.filter = new TLRPC.TL_inputMessagesFilterDocument();
        req.limit = MORE_FROM_SEARCH;
        if (chat == null || !ChatObject.isChannelAndNotMegaGroup(chat)) {
            final long fromId = message.getFromChatId();
            if (fromId != 0) {
                req.from_id = getMessagesController().getInputPeer(fromId);
                req.flags |= 1;
            }
        }
        getConnectionsManager().sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (destroyed || moreFrom == null || getParentActivity() == null || !(response instanceof TLRPC.messages_Messages)) {
                return;
            }
            final TLRPC.messages_Messages res = (TLRPC.messages_Messages) response;
            getMessagesController().putUsers(res.users, false);
            getMessagesController().putChats(res.chats, false);
            final ArrayList<MessageObject> found = new ArrayList<>();
            for (TLRPC.Message raw : res.messages) {
                final MessageObject other = new MessageObject(currentAccount, raw, false, false);
                if (other.getId() != message.getId() && TigiArticle.isArticle(other)) {
                    found.add(other);
                    if (found.size() == MORE_FROM_LIMIT) {
                        break;
                    }
                }
            }
            bindMoreFrom(found);
        }));
    }

    private void bindMoreFrom(ArrayList<MessageObject> found) {
        moreFrom.removeAllViews();
        if (found.isEmpty()) {
            return;
        }
        final Context context = getParentActivity();
        final TLObject peer = author();
        final String name = peer instanceof TLRPC.User ? UserObject.getFirstName((TLRPC.User) peer) : peer instanceof TLRPC.Chat ? ((TLRPC.Chat) peer).title : meta.author;
        final TextView header = new TextView(context);
        header.setText(LocaleController.formatString(R.string.NilakMoreFrom, name));
        header.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        header.setTypeface(TigiStyle.displayExtraBold());
        header.setTextColor(headingInk());
        header.setSingleLine(true);
        header.setEllipsize(TextUtils.TruncateAt.END);
        moreFrom.addView(header, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 6, 0, 6, 10));
        LinearLayout row = null;
        for (int i = 0; i < found.size(); i++) {
            if (i % 2 == 0) {
                row = new LinearLayout(context);
                row.setOrientation(LinearLayout.HORIZONTAL);
                moreFrom.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, i == 0 ? 0 : 12, 0, 0));
            }
            row.addView(moreFromCard(context, found.get(i), MORE_FROM_COLORS[i % MORE_FROM_COLORS.length]),
                LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, i % 2 == 0 ? 0 : 6, 0, i % 2 == 0 ? 6 : 0, 0));
        }
        if (found.size() % 2 == 1) {
            row.addView(new View(context), LayoutHelper.createLinear(0, 1, 1f, 6, 0, 0, 0));
        }
    }

    private View moreFromCard(Context context, MessageObject other, int[] colors) {
        final LinearLayout card = pageCard(context);
        card.setPadding(dp(10), dp(10), dp(10), dp(12));
        final View band = new View(context);
        final android.graphics.drawable.GradientDrawable fill = new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, colors);
        fill.setCornerRadius(dp(14));
        band.setBackground(fill);
        card.addView(band, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 72));
        final TextView title = new TextView(context);
        title.setText(TigiArticle.titleOf(other));
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        title.setTypeface(TigiStyle.displayBold());
        title.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(title, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 2, 10, 2, 0));
        final int minutes = TigiArticle.minutesOf(other);
        final TextView sub = new TextView(context);
        sub.setText(minutes > 0 ? LocaleController.formatString(R.string.NilakReadMinutes, minutes) : LocaleController.formatDateAudio(other.messageOwner.date, false));
        sub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        sub.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        card.addView(sub, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 2, 4, 2, 0));
        card.setOnClickListener(v -> open(this, other));
        return card;
    }

    private void share() {
        if (message == null) {
            return;
        }
        TigiShare.showArticle(this, message);
    }
}
