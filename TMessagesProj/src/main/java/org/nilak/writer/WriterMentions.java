package org.nilak.writer;

import android.text.TextUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;

import java.util.HashSet;
import java.util.regex.Pattern;

/**
 * A line that is only an @mention shows as a card: the person's or channel's photo, name and what it is. The peer comes
 * from what the app already knows, or is looked up once by username.
 */
public final class WriterMentions {

    private static final Pattern ONLY_MENTION = Pattern.compile("^@([A-Za-z][A-Za-z0-9_]{3,31})$");
    /** Usernames already asked for, so a missing one is not asked for again on every draw */
    private static final HashSet<String> requested = new HashSet<>();

    private WriterMentions() {
    }

    /** The username when the text is a single @mention and nothing else, otherwise null */
    public static String onlyMention(CharSequence text) {
        if (TextUtils.isEmpty(text)) {
            return null;
        }
        final java.util.regex.Matcher matcher = ONLY_MENTION.matcher(text.toString().trim());
        return matcher.matches() ? matcher.group(1) : null;
    }

    /** The user or chat behind the username, looking it up once when unknown; `onFound` runs when a lookup succeeds */
    public static TLObject peer(int account, String username, Runnable onFound) {
        final MessagesController controller = MessagesController.getInstance(account);
        final TLObject known = controller.getUserOrChat(username);
        if (known != null || !requested.add(account + ":" + username.toLowerCase())) {
            return known;
        }
        controller.getUserNameResolver().resolve(username, peerId -> AndroidUtilities.runOnUIThread(() -> {
            if (peerId != null && peerId != 0 && onFound != null) {
                onFound.run();
            }
        }));
        return null;
    }

    public static String title(TLObject peer, String username) {
        if (peer instanceof TLRPC.User) {
            return UserObject.getUserName((TLRPC.User) peer);
        }
        if (peer instanceof TLRPC.Chat) {
            return ((TLRPC.Chat) peer).title;
        }
        return "@" + username;
    }

    /** "@name · 12.4K subscribers", "@name · Bot", or just "@name" while the peer is unknown */
    public static String subtitle(TLObject peer, String username) {
        final String handle = "@" + username;
        if (peer instanceof TLRPC.User) {
            return ((TLRPC.User) peer).bot ? handle + " · " + LocaleController.getString(R.string.NilakMentionBot) : handle;
        }
        if (peer instanceof TLRPC.Chat) {
            final TLRPC.Chat chat = (TLRPC.Chat) peer;
            final boolean isChannel = ChatObject.isChannelAndNotMegaGroup(chat);
            if (chat.participants_count > 0) {
                return handle + " · " + LocaleController.formatPluralStringComma(isChannel ? "Subscribers" : "Members", chat.participants_count);
            }
            return handle + " · " + LocaleController.getString(isChannel ? R.string.NilakMentionChannel : R.string.NilakMentionGroup);
        }
        return handle;
    }

    /** The dialog id to open: positive for a user, negative for a chat; 0 while unknown */
    public static long dialogId(TLObject peer) {
        if (peer instanceof TLRPC.User) {
            return ((TLRPC.User) peer).id;
        }
        if (peer instanceof TLRPC.Chat) {
            return -((TLRPC.Chat) peer).id;
        }
        return 0;
    }
}
