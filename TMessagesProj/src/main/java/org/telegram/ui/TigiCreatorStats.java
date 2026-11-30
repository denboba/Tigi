package org.telegram.ui;

import android.text.TextUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;

/**
 * The numbers behind the creator dashboard, worked out from the person's own posts: views, reactions, shares and
 * comments per post, by period. Charts that need the server's channel statistics are not here; the dashboard links
 * to Telegram's statistics screen for those.
 */
final class TigiCreatorStats {

    static final int TYPE_PHOTO = 0;
    static final int TYPE_VIDEO = 1;
    static final int TYPE_BARRUU = 2;
    static final int TYPE_TEXT = 3;
    static final int TYPE_COUNT = 4;

    private static final int PAGE = 100;
    private static final int MAX_PAGES = 3;
    private static final int DAY = 24 * 60 * 60;
    /** History older than twice the longest period is never needed */
    private static final int OLDEST_NEEDED = 2 * 90 * DAY;
    private static final long CACHE_MS = 10 * 60 * 1000;

    /** One post as the dashboard counts it (an album counts once) */
    static final class Post {
        MessageObject message;
        int date;
        int views;
        int reactions;
        int shares;
        int comments;
        int type;
    }

    /** The posts of one account's own channel, newest first */
    static final class Data {
        final ArrayList<Post> posts = new ArrayList<>();
        /** The oldest post date loaded: periods reaching further back are only partly known */
        int oldestDate;
        boolean isComplete;
        long loadedAt;
    }

    private static final Data[] cache = new Data[16];

    private TigiCreatorStats() {
    }

    static Data cached(int account) {
        final Data data = account >= 0 && account < cache.length ? cache[account] : null;
        return data != null && System.currentTimeMillis() - data.loadedAt < CACHE_MS ? data : null;
    }

    /** Loads the own channel's recent posts (up to three pages), or returns the copy loaded in the last minutes */
    static void load(int account, TLRPC.Chat channel, boolean force, Utilities.Callback<Data> onDone) {
        final Data fresh = force ? null : cached(account);
        if (fresh != null || channel == null) {
            onDone.run(fresh != null ? fresh : new Data());
            return;
        }
        final Data data = new Data();
        loadPage(account, channel, data, 0, 0, onDone);
    }

    private static void loadPage(int account, TLRPC.Chat channel, Data data, int offsetId, int page, Utilities.Callback<Data> onDone) {
        final TLRPC.TL_messages_getHistory req = new TLRPC.TL_messages_getHistory();
        req.peer = MessagesController.getInstance(account).getInputPeer(-channel.id);
        req.limit = PAGE;
        req.offset_id = offsetId;
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (!(response instanceof TLRPC.messages_Messages)) {
                finish(account, data, onDone);
                return;
            }
            final TLRPC.messages_Messages res = (TLRPC.messages_Messages) response;
            MessagesController.getInstance(account).putUsers(res.users, false);
            MessagesController.getInstance(account).putChats(res.chats, false);
            final int now = ConnectionsManager.getInstance(account).getCurrentTime();
            final HashSet<Long> albums = new HashSet<>();
            for (Post post : data.posts) {
                if (post.message.getGroupId() != 0) {
                    albums.add(post.message.getGroupId());
                }
            }
            int lastId = 0;
            for (TLRPC.Message raw : res.messages) {
                lastId = raw.id;
                data.oldestDate = raw.date;
                if (raw instanceof TLRPC.TL_messageService || raw instanceof TLRPC.TL_messageEmpty) {
                    continue;
                }
                final MessageObject message = new MessageObject(account, raw, false, false);
                if (message.getGroupId() != 0 && !albums.add(message.getGroupId())) {
                    continue;
                }
                data.posts.add(toPost(message));
            }
            final boolean isLast = res.messages.size() < PAGE;
            if (isLast) {
                data.isComplete = true;
            }
            if (isLast || page + 1 >= MAX_PAGES || data.oldestDate < now - OLDEST_NEEDED) {
                finish(account, data, onDone);
            } else {
                loadPage(account, channel, data, lastId, page + 1, onDone);
            }
        }));
    }

    private static void finish(int account, Data data, Utilities.Callback<Data> onDone) {
        data.loadedAt = System.currentTimeMillis();
        if (account >= 0 && account < cache.length) {
            cache[account] = data;
        }
        onDone.run(data);
    }

    private static Post toPost(MessageObject message) {
        final TLRPC.Message raw = message.messageOwner;
        final Post post = new Post();
        post.message = message;
        post.date = raw.date;
        post.views = raw.views;
        post.shares = raw.forwards;
        post.comments = raw.replies != null ? raw.replies.replies : 0;
        if (raw.reactions != null) {
            for (TLRPC.ReactionCount count : raw.reactions.results) {
                post.reactions += count.count;
            }
        }
        if (TigiArticle.isArticle(message)) {
            post.type = TYPE_BARRUU;
        } else if (message.isPhoto()) {
            post.type = TYPE_PHOTO;
        } else if (message.isVideo() || message.isRoundVideo() || message.isGif()) {
            post.type = TYPE_VIDEO;
        } else {
            post.type = TYPE_TEXT;
        }
        return post;
    }

    /** Posts of the last `days` days, ending `endAgoDays` days ago (0: up to now) */
    static ArrayList<Post> inPeriod(Data data, int now, int days, int endAgoDays) {
        final ArrayList<Post> result = new ArrayList<>();
        final int end = now - endAgoDays * DAY;
        final int start = end - days * DAY;
        for (Post post : data.posts) {
            if (post.date > start && post.date <= end) {
                result.add(post);
            }
        }
        return result;
    }

    /** Whether the period before this one is fully loaded, so a change can be shown */
    static boolean knowsPrevious(Data data, int now, int days) {
        return data.isComplete || data.oldestDate <= now - 2 * days * DAY;
    }

    static int sumViews(ArrayList<Post> posts) {
        int sum = 0;
        for (Post post : posts) {
            sum += post.views;
        }
        return sum;
    }

    static int sumReactions(ArrayList<Post> posts) {
        int sum = 0;
        for (Post post : posts) {
            sum += post.reactions;
        }
        return sum;
    }

    static int sumShares(ArrayList<Post> posts) {
        int sum = 0;
        for (Post post : posts) {
            sum += post.shares;
        }
        return sum;
    }

    /** Average views over every loaded post (0 without posts) */
    static float averageViews(Data data) {
        return data.posts.isEmpty() ? 0 : sumViews(data.posts) / (float) data.posts.size();
    }

    /** The posts with the most views, at most `count` */
    static ArrayList<Post> top(ArrayList<Post> posts, int count) {
        final ArrayList<Post> sorted = new ArrayList<>(posts);
        Collections.sort(sorted, (a, b) -> Integer.compare(b.views, a.views));
        return new ArrayList<>(sorted.subList(0, Math.min(count, sorted.size())));
    }

    /** Views of the posts published on each of `buckets` equal slices of the period, oldest first */
    static int[] viewsBySlice(ArrayList<Post> posts, int now, int days, int buckets) {
        final int[] values = new int[buckets];
        final int start = now - days * DAY;
        final float slice = days * DAY / (float) buckets;
        for (Post post : posts) {
            final int index = Math.min(buckets - 1, Math.max(0, (int) ((post.date - start) / slice)));
            values[index] += post.views;
        }
        return values;
    }

    /** Average views per post type, -1 for a type without posts */
    static float[] averageByType(ArrayList<Post> posts) {
        final float[] sums = new float[TYPE_COUNT];
        final int[] counts = new int[TYPE_COUNT];
        for (Post post : posts) {
            sums[post.type] += post.views;
            counts[post.type]++;
        }
        final float[] result = new float[TYPE_COUNT];
        for (int i = 0; i < TYPE_COUNT; i++) {
            result[i] = counts[i] > 0 ? sums[i] / counts[i] : -1;
        }
        return result;
    }

    /**
     * The two-hour window of the day (local time) whose posts got the most views on average, as its first hour, or
     * -1 when there are too few posts to tell
     */
    static int bestHour(ArrayList<Post> posts, int minPosts) {
        if (posts.size() < minPosts) {
            return -1;
        }
        final float[] sums = new float[12];
        final int[] counts = new int[12];
        final java.util.Calendar calendar = java.util.Calendar.getInstance();
        for (Post post : posts) {
            calendar.setTimeInMillis(post.date * 1000L);
            final int window = calendar.get(java.util.Calendar.HOUR_OF_DAY) / 2;
            sums[window] += post.views;
            counts[window]++;
        }
        int best = -1;
        float bestAverage = 0;
        for (int i = 0; i < 12; i++) {
            // A window needs at least two posts, so one lucky post doesn't decide
            if (counts[i] >= 2 && sums[i] / counts[i] > bestAverage) {
                bestAverage = sums[i] / counts[i];
                best = i;
            }
        }
        return best < 0 ? -1 : best * 2;
    }

    /** A short title for a post: its first line, the Barruu title, or empty */
    static String titleOf(MessageObject message) {
        if (TigiArticle.isArticle(message)) {
            return TigiArticle.titleOf(message);
        }
        final CharSequence text = message.caption != null ? message.caption : message.messageText;
        if (TextUtils.isEmpty(text)) {
            return "";
        }
        final String first = text.toString().trim().split("\n", 2)[0].trim();
        return first;
    }
}
