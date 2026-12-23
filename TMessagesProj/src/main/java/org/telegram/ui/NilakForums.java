package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_forum;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.LayoutHelper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;

/**
 * Communities in Nilak are Telegram groups with topics (forums). This finds them, peeks at their topics and draws the
 * card with Join that the Communities tab and first run share. Telegram has no group recommendations, so communities
 * are found by searching public chats and keeping the forums.
 */
public final class NilakForums {

    private static final int SEARCH_LIMIT = 30;
    private static final int PEEK_TOPICS = 3;
    public static final int AVATAR_RADIUS = 17;
    /** Words that find general communities, with the person's own country's words first */
    private static final String[] COMMUNITY_WORDS = {"community", "forum", "club", "hub", "group", "talk"};

    /** A forum's topic count and first topic names, kept for the session */
    private static final HashMap<Long, Peek> peeks = new HashMap<>();

    public static final class Peek {
        public final int count;
        public final ArrayList<String> titles;

        Peek(int count, ArrayList<String> titles) {
            this.count = count;
            this.titles = titles;
        }
    }

    private NilakForums() {
    }

    public static boolean isForum(TLRPC.Chat chat) {
        return chat != null && chat.megagroup && chat.forum && !chat.monoforum;
    }

    /** The forums the person is in, in the order of their chats list (most recent activity first) */
    public static ArrayList<TLRPC.Chat> joined(int account) {
        final MessagesController controller = MessagesController.getInstance(account);
        final ArrayList<TLRPC.Chat> out = new ArrayList<>();
        final HashSet<Long> seen = new HashSet<>();
        for (TLRPC.Dialog dialog : controller.getAllDialogs()) {
            if (dialog.id >= 0) {
                continue;
            }
            final TLRPC.Chat chat = controller.getChat(-dialog.id);
            if (isForum(chat) && !ChatObject.isNotInChat(chat) && seen.add(chat.id)) {
                out.add(chat);
            }
        }
        return out;
    }

    /** Search words for "For you": the person's country first, then general community words and their interests */
    public static ArrayList<String> forYouQueries(ArrayList<String> interests) {
        final ArrayList<String> out = new ArrayList<>(TigiRegion.countryQueries());
        Collections.addAll(out, COMMUNITY_WORDS);
        if (interests != null) {
            out.addAll(interests);
        }
        return out;
    }

    /** Public forums for these words, one search after another, the person's language first, then the biggest */
    public static void search(int account, ArrayList<String> queries, Utilities.Callback<ArrayList<TLRPC.Chat>> done) {
        final ArrayList<String> queue = new ArrayList<>(queries);
        final ArrayList<TLRPC.Chat> found = new ArrayList<>();
        final HashSet<Long> ids = new HashSet<>();
        final String language = TigiRegion.language();
        final Runnable[] stepper = new Runnable[1];
        stepper[0] = () -> {
            if (queue.isEmpty()) {
                Collections.sort(found, (a, b) -> {
                    final boolean ma = TigiRegion.matchesScript(a.title, language);
                    final boolean mb = TigiRegion.matchesScript(b.title, language);
                    return ma != mb ? (ma ? -1 : 1) : b.participants_count - a.participants_count;
                });
                done.run(found);
                return;
            }
            final TLRPC.TL_contacts_search req = new TLRPC.TL_contacts_search();
            req.q = queue.remove(0);
            req.limit = SEARCH_LIMIT;
            ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
                if (response instanceof TLRPC.TL_contacts_found) {
                    final TLRPC.TL_contacts_found res = (TLRPC.TL_contacts_found) response;
                    MessagesController.getInstance(account).putUsers(res.users, false);
                    MessagesController.getInstance(account).putChats(res.chats, false);
                    for (TLRPC.Chat chat : res.chats) {
                        if (isForum(chat) && ChatObject.isPublic(chat) && !chat.restricted && ids.add(chat.id)) {
                            found.add(chat);
                        }
                    }
                }
                stepper[0].run();
            }));
        };
        stepper[0].run();
    }

    /** The forum's topic count and first topic names; `done` runs at once when they are known */
    public static void peek(int account, TLRPC.Chat chat, Utilities.Callback<Peek> done) {
        final Peek known = peeks.get(chat.id);
        if (known != null) {
            done.run(known);
            return;
        }
        final TL_forum.TL_messages_getForumTopics req = new TL_forum.TL_messages_getForumTopics();
        req.peer = MessagesController.getInputPeer(chat);
        req.limit = PEEK_TOPICS + 1;
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (!(response instanceof TLRPC.TL_messages_forumTopics)) {
                return;
            }
            final TLRPC.TL_messages_forumTopics res = (TLRPC.TL_messages_forumTopics) response;
            final ArrayList<String> titles = new ArrayList<>();
            for (TLRPC.TL_forumTopic topic : res.topics) {
                if (!topic.hidden && !TextUtils.isEmpty(topic.title) && titles.size() < PEEK_TOPICS) {
                    titles.add(topic.title);
                }
            }
            final Peek peek = new Peek(Math.max(res.count, res.topics.size()), titles);
            peeks.put(chat.id, peek);
            done.run(peek);
        }));
    }

    /** A rounded-square avatar, as communities are drawn (people stay round) */
    public static BackupImageView avatar(Context context, int account, TLRPC.Chat chat, int sizeDp) {
        final BackupImageView image = new BackupImageView(context);
        final int radius = dp(AVATAR_RADIUS * sizeDp / 54f);
        image.setRoundRadius(radius);
        final AvatarDrawable drawable = new AvatarDrawable();
        drawable.setInfo(account, chat);
        drawable.setRoundRadius(radius);
        image.setForUserOrChat(chat, drawable);
        return image;
    }

    /** "826 members · 14 topics" (the topics once known) */
    public static String summary(TLRPC.Chat chat, Peek peek) {
        final StringBuilder out = new StringBuilder();
        if (chat.participants_count > 0) {
            out.append(LocaleController.formatPluralStringComma("Members", chat.participants_count));
        }
        if (peek != null && peek.count > 0) {
            out.append(out.length() > 0 ? " · " : "").append(LocaleController.formatPluralString("NilakForumsTopicCount", peek.count));
        }
        return out.toString();
    }

    /**
     * A community card: its avatar, name, members and topics, a peek at the topic names, and Join. `onJoined` runs once
     * Telegram has added the person; `onOpen` runs on a tap when they are in it already.
     */
    public static View card(BaseFragment fragment, TLRPC.Chat chat, boolean isFlat, Runnable onJoined, Runnable onOpen) {
        final Context context = fragment.getParentActivity();
        final int account = fragment.getCurrentAccount();
        final int ink = Theme.getColor(Theme.key_windowBackgroundWhiteBlackText);
        final int gray = Theme.getColor(Theme.key_windowBackgroundWhiteGrayText);
        final LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(12), dp(12), dp(12), dp(12));
        final int surface = TigiLilac.on() ? TigiLilac.card() : Theme.getColor(Theme.key_windowBackgroundWhite);
        if (isFlat) {
            final android.graphics.drawable.GradientDrawable frame = new android.graphics.drawable.GradientDrawable();
            frame.setCornerRadius(dp(20));
            frame.setColor(surface);
            frame.setStroke(Math.max(1, dp(1)), Theme.multAlpha(TigiStyle.accent(), 0.12f));
            card.setBackground(frame);
        } else {
            card.setBackground(Theme.createRoundRectDrawable(dp(20), surface));
            card.setElevation(dp(1));
        }
        card.addView(avatar(context, account, chat, 54), LayoutHelper.createLinear(54, 54));

        final LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        final TextView name = new TextView(context);
        name.setText(chat.title);
        name.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        name.setTypeface(TigiStyle.displayExtraBold());
        name.setTextColor(ink);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(name);
        final TextView meta = new TextView(context);
        meta.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        meta.setTextColor(gray);
        meta.setSingleLine(true);
        meta.setEllipsize(TextUtils.TruncateAt.END);
        meta.setText(summary(chat, peeks.get(chat.id)));
        texts.addView(meta, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));
        final LinearLayout tags = new LinearLayout(context);
        tags.setOrientation(LinearLayout.HORIZONTAL);
        texts.addView(tags, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 0));
        card.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 12, 0, 10, 0));
        peek(account, chat, peek -> {
            meta.setText(summary(chat, peek));
            tags.removeAllViews();
            for (String title : peek.titles) {
                final TextView tag = new TextView(context);
                tag.setText("# " + title);
                tag.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
                tag.setTextColor(TigiStyle.accent());
                tag.setSingleLine(true);
                tag.setEllipsize(TextUtils.TruncateAt.END);
                tag.setMaxWidth(dp(96));
                tag.setPadding(dp(7), dp(2), dp(7), dp(2));
                tag.setBackground(Theme.createRoundRectDrawable(dp(8), Theme.multAlpha(TigiStyle.accent(), 0.08f)));
                tags.addView(tag, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 5, 0));
            }
        });

        final TextView join = new TextView(context);
        join.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        join.setTypeface(TigiStyle.displayBold());
        join.setGravity(Gravity.CENTER);
        join.setPadding(dp(14), 0, dp(14), 0);
        bindJoin(join, !ChatObject.isNotInChat(chat));
        join.setOnClickListener(v -> {
            final TLRPC.Chat current = MessagesController.getInstance(account).getChat(chat.id);
            if (join.isSelected() || current == null || !ChatObject.isNotInChat(current)) {
                if (onOpen != null) {
                    onOpen.run();
                }
                return;
            }
            bindJoin(join, true);
            MessagesController.getInstance(account).addUserToChat(chat.id, UserConfig.getInstance(account).getCurrentUser(), 0, null, fragment, true, () -> {
                if (onJoined != null) {
                    onJoined.run();
                }
            }, error -> {
                bindJoin(join, false);
                return true;
            });
        });
        card.addView(join, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 34));
        card.setOnClickListener(v -> {
            final TLRPC.Chat current = MessagesController.getInstance(account).getChat(chat.id);
            if (current != null && !ChatObject.isNotInChat(current) && onOpen != null) {
                onOpen.run();
            } else {
                join.performClick();
            }
        });
        return card;
    }

    private static void bindJoin(TextView join, boolean isJoined) {
        join.setSelected(isJoined);
        join.setText(LocaleController.getString(isJoined ? R.string.NilakForumsJoined : R.string.NilakForumsJoin));
        join.setTextColor(isJoined ? 0xFF22A06B : 0xFFFFFFFF);
        join.setBackground(isJoined ? Theme.createRoundRectDrawable(dp(17), 0x2622A06B) : TigiStyle.primaryPill(17));
    }
}
