package org.nilak.writer;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.TigiArticle;

/**
 * Sends a Barruu into a chat and waits for the server's answer. Used by the writer, which sends straight to the chat
 * a Barruu was started from, and by the Publish screen, which first lets the person pick a channel.
 */
final class WriterSender implements NotificationCenter.NotificationCenterDelegate {

    interface Host {
        void onBusy(boolean busy);

        void onSent(boolean isStillUploading);

        /** Whether the screen that sends is closing, so a late answer changes nothing */
        boolean isClosing();
    }

    private static final long SLOW_UPLOAD_MS = 90_000;
    private static final long EDIT_SETTLE_MS = 1500;

    private final BaseFragment fragment;
    private final WriterDoc doc;
    private final Host host;
    private MessageObject editing;
    private boolean isSending;
    /** The chat the Barruu is being sent to while waiting for the server (0 = not waiting) */
    private long waitingDialog;
    private boolean isWaitingEdit;
    private boolean isObserving;

    private final Runnable slowUpload = () -> {
        if (waitingDialog != 0) {
            // Big Barruu keep uploading in the background: say so plainly and let the person go on
            finish(true);
        }
    };

    WriterSender(BaseFragment fragment, WriterDoc doc, MessageObject editing, Host host) {
        this.fragment = fragment;
        this.doc = doc;
        this.editing = editing;
        this.host = host;
    }

    boolean isEditing() {
        return editing != null || doc.editMessageId != 0;
    }

    /** The chat this Barruu goes to without asking: the edited post's chat or the chat it was started from (0 = ask) */
    long knownDialog() {
        if (editing != null) {
            return editing.getDialogId();
        }
        if (doc.editMessageId != 0) {
            return doc.editDialogId;
        }
        return doc.targetDialogId;
    }

    /** Sends to the known chat, after finding the published post of an edit; `askChannel` runs when no chat is known */
    void send(String topic, boolean isShownInRead, boolean shouldNotify, Runnable askChannel) {
        if (isSending) {
            return;
        }
        if (editing == null && doc.editMessageId != 0) {
            findEditedPost(() -> send(topic, isShownInRead, shouldNotify, askChannel));
            return;
        }
        if (editing != null) {
            final long dialog = editing.getDialogId();
            final TLRPC.Chat chat = dialog < 0 ? fragment.getMessagesController().getChat(-dialog) : null;
            if (dialog > 0 || chat != null && (ChatObject.canPost(chat) || !ChatObject.isChannelAndNotMegaGroup(chat))) {
                sendTo(dialog, topic, isShownInRead, shouldNotify);
                return;
            }
        }
        if (doc.targetDialogId != 0) {
            sendTo(doc.targetDialogId, topic, isShownInRead, shouldNotify);
            return;
        }
        if (askChannel != null) {
            askChannel.run();
        }
    }

    private void findEditedPost(Runnable then) {
        final TLRPC.Chat chat = doc.editDialogId < 0 ? fragment.getMessagesController().getChat(-doc.editDialogId) : null;
        final TLObject req;
        if (chat != null && ChatObject.isChannel(chat)) {
            final TLRPC.TL_channels_getMessages channelReq = new TLRPC.TL_channels_getMessages();
            channelReq.channel = MessagesController.getInputChannel(chat);
            channelReq.id.add(doc.editMessageId);
            req = channelReq;
        } else if (doc.editDialogId != 0) {
            // Groups and private chats keep their messages in one shared list
            final TLRPC.TL_messages_getMessages plainReq = new TLRPC.TL_messages_getMessages();
            plainReq.id.add(doc.editMessageId);
            req = plainReq;
        } else {
            doc.editMessageId = 0;
            then.run();
            return;
        }
        isSending = true;
        host.onBusy(true);
        fragment.getConnectionsManager().sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            isSending = false;
            host.onBusy(false);
            if (response instanceof TLRPC.messages_Messages && !((TLRPC.messages_Messages) response).messages.isEmpty()
                && !(((TLRPC.messages_Messages) response).messages.get(0) instanceof TLRPC.TL_messageEmpty)) {
                final TLRPC.messages_Messages res = (TLRPC.messages_Messages) response;
                fragment.getMessagesController().putChats(res.chats, false);
                fragment.getMessagesController().putUsers(res.users, false);
                editing = new MessageObject(fragment.getCurrentAccount(), res.messages.get(0), false, false);
            } else {
                // The post is gone: it goes out as a new Barruu
                doc.editMessageId = 0;
            }
            then.run();
        }));
    }

    void sendTo(long dialogId, String topic, boolean isShownInRead, boolean shouldNotify) {
        if (dialogId == 0 || isSending || fragment.getParentActivity() == null) {
            return;
        }
        isSending = true;
        host.onBusy(true);
        observe(true);
        waitingDialog = dialogId;
        isWaitingEdit = editing != null;
        // Always a .nilak file: packed here, posted as a file, downloaded and read as a file
        WriterExport.publish(fragment.getCurrentAccount(), dialogId, doc, topic, isShownInRead, shouldNotify, editing, isHandedOver -> {
            if (host.isClosing()) {
                return;
            }
            if (!isHandedOver) {
                fail(LocaleController.getString(R.string.NilakArticleFailed));
                return;
            }
            if (isWaitingEdit) {
                // An edit replaces the file of an existing post: done once it is handed over
                AndroidUtilities.runOnUIThread(() -> finish(false), EDIT_SETTLE_MS);
            } else {
                AndroidUtilities.runOnUIThread(slowUpload, SLOW_UPLOAD_MS);
            }
        });
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (waitingDialog == 0) {
            return;
        }
        if (id == NotificationCenter.messageReceivedByServer) {
            final long did = args.length > 3 && args[3] instanceof Long ? (Long) args[3] : 0;
            // Only the Barruu file itself (the polls of a Barruu are sent to the same chat just before it)
            final boolean isBarruu = args.length > 2 && args[2] instanceof TLRPC.Message
                && TigiArticle.isArticle(new MessageObject(fragment.getCurrentAccount(), (TLRPC.Message) args[2], false, false));
            if (did == waitingDialog && isBarruu) {
                finish(false);
            }
        } else if (id == NotificationCenter.messageSendError) {
            fail(LocaleController.getString(R.string.NilakWriterSendFailed));
        }
    }

    /** Something went wrong: a dialog that stays until read, and the Barruu stays as a draft */
    private void fail(String message) {
        waitingDialog = 0;
        isSending = false;
        observe(false);
        AndroidUtilities.cancelRunOnUIThread(slowUpload);
        host.onBusy(false);
        if (fragment.getParentActivity() == null) {
            return;
        }
        final AlertDialog.Builder builder = new AlertDialog.Builder(fragment.getParentActivity());
        builder.setTitle(LocaleController.getString(R.string.NilakWriterNotPublished));
        builder.setMessage(message + "\n\n" + LocaleController.getString(R.string.NilakWriterDraftKept));
        builder.setPositiveButton(LocaleController.getString(R.string.OK), null);
        fragment.showDialog(builder.create());
    }

    private void finish(boolean isStillUploading) {
        if (waitingDialog == 0 && !isStillUploading) {
            return;
        }
        waitingDialog = 0;
        observe(false);
        AndroidUtilities.cancelRunOnUIThread(slowUpload);
        WriterHomeActivity.publishedMessage = LocaleController.getString(isStillUploading ? R.string.NilakWriterStillUploading
            : isWaitingEdit ? R.string.NilakWriterUpdated : R.string.NilakWriterPublishedDone);
        host.onSent(isStillUploading);
    }

    /** Stops listening; called when the screen that sends goes away */
    void release() {
        observe(false);
        AndroidUtilities.cancelRunOnUIThread(slowUpload);
    }

    private void observe(boolean shouldObserve) {
        if (isObserving == shouldObserve) {
            return;
        }
        isObserving = shouldObserve;
        final NotificationCenter center = NotificationCenter.getInstance(fragment.getCurrentAccount());
        if (shouldObserve) {
            center.addObserver(this, NotificationCenter.messageReceivedByServer);
            center.addObserver(this, NotificationCenter.messageSendError);
        } else {
            center.removeObserver(this, NotificationCenter.messageReceivedByServer);
            center.removeObserver(this, NotificationCenter.messageSendError);
        }
    }
}
