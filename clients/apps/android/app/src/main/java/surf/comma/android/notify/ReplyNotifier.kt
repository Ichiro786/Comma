package surf.comma.android.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import surf.comma.android.R
import surf.comma.android.chat.live.AgentRequestStrings

/** The two notification channels and the reply notifications posted in them. */
internal class ReplyNotifier(context: Context) : ReplyPoster, CheckPoster {
    private val app = context.applicationContext
    private val manager = app.getSystemService(NotificationManager::class.java)

    fun createChannels() {
        manager.createNotificationChannels(listOf(
            NotificationChannel(CHANNEL_REPLIES, app.getString(R.string.notify_channel_replies),
                NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = app.getString(R.string.notify_channel_replies_description)
            },
            // Only seen while a hold outlives the system's delay before showing it; never alerts.
            NotificationChannel(CHANNEL_RECEIVING, app.getString(R.string.notify_channel_receiving),
                NotificationManager.IMPORTANCE_MIN).apply {
                description = app.getString(R.string.notify_channel_receiving_description)
                setShowBadge(false)
            },
            NotificationChannel(CHANNEL_REQUESTS, app.getString(R.string.notify_channel_requests),
                NotificationManager.IMPORTANCE_HIGH).apply {
                description = app.getString(R.string.notify_channel_requests_description)
            },
        ))
    }

    /** Whether a reply notification would reach the user at all. */
    override fun canPost(): Boolean = permissionGranted() && manager.areNotificationsEnabled() &&
        manager.getNotificationChannel(CHANNEL_REPLIES)?.importance != NotificationManager.IMPORTANCE_NONE

    override fun permissionGranted(): Boolean =
        app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Posts or replaces the conversation's reply notification. */
    override fun post(notice: ReplyNotice) {
        if (!permissionGranted()) return
        val link = ReplyLink.of(notice)
        val tag = replyTag(link.accountTag, notice.conversationId)
        // The core words it: who speaks and what they said.
        val title = notice.title
        val text = notice.body
        val open = PendingIntent.getActivity(app, tag.hashCode(), link.intent(app),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // The lock screen shows that a reply came, not what it says.
        val public = Notification.Builder(app, CHANNEL_REPLIES)
            .setSmallIcon(R.drawable.ic_cue_mark)
            .setContentTitle(app.getString(R.string.app_name))
            .setContentText(app.getString(R.string.notify_reply_public))
            .build()
        val notification = Notification.Builder(app, CHANNEL_REPLIES)
            .setSmallIcon(R.drawable.ic_cue_mark)
            .setColor(app.getColor(R.color.token_bg_brand_solid))
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        try {
            manager.notify(tag, REPLY_ID, notification)
        } catch (_: SecurityException) {
            // Permission revoked between the check and the post.
        }
    }

    /** The person has the chat in front of them: its reply and request notifications go. */
    override fun cancel(accountTag: String, conversationId: String) {
        cancelReply(accountTag, conversationId)
        val requests = requestTag(accountTag, conversationId, "")
        manager.activeNotifications.forEach {
            if (it.tag?.startsWith(requests) == true) manager.cancel(it.tag, it.id)
        }
    }

    override fun cancelReply(accountTag: String, conversationId: String) =
        manager.cancel(replyTag(accountTag, conversationId), REPLY_ID)

    override fun replyShowing(accountTag: String, conversationId: String): Boolean {
        val tag = replyTag(accountTag, conversationId)
        return manager.activeNotifications.any { it.tag == tag && it.id == REPLY_ID }
    }

    /** Posts a notification for a request that waits; tapping it opens the chat at the message it answers. */
    override fun postRequest(notice: RequestNotice) {
        if (!permissionGranted()) return
        val request = notice.request
        val link = ReplyLink(accountTag(notice.accountId), notice.conversationId, request.sourceMessageId.orEmpty(),
            workspaceId = notice.workspaceId)
        val tag = requestTag(link.accountTag, notice.conversationId, request.id)
        val words = AgentRequestStrings(app)
        val title = words.title(request)
        val text = request.taskDraft?.prompt?.take(REQUEST_TEXT_CHARS) ?: words.body(request)
        val open = PendingIntent.getActivity(app, tag.hashCode(), link.intent(app),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // The lock screen shows that an answer is wanted, not for what.
        val public = Notification.Builder(app, CHANNEL_REQUESTS)
            .setSmallIcon(R.drawable.ic_cue_mark)
            .setContentTitle(app.getString(R.string.app_name))
            .setContentText(app.getString(R.string.notify_request_public))
            .build()
        val builder = Notification.Builder(app, CHANNEL_REQUESTS)
            .setSmallIcon(R.drawable.ic_cue_mark)
            .setColor(app.getColor(R.color.token_bg_brand_solid))
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setShowWhen(true)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(open)
        request.expiresAt?.let { end ->
            val left = end - System.currentTimeMillis()
            if (left > 0) builder.setTimeoutAfter(left)
        }
        try {
            manager.notify(tag, REQUEST_ID, builder.build())
        } catch (_: SecurityException) {
            // Permission revoked between the check and the post.
        }
    }

    override fun cancelRequest(accountTag: String, conversationId: String, requestId: String) =
        manager.cancel(requestTag(accountTag, conversationId, requestId), REQUEST_ID)

    /** Every reply notification, or only those of accounts other than [keepAccountTag]. */
    override fun cancelReplies(keepAccountTag: String?) {
        manager.activeNotifications.forEach {
            val account = replyTagAccount(it.tag) ?: return@forEach
            if (account != keepAccountTag) manager.cancel(it.tag, it.id)
        }
    }

    /** The quiet notification a background hold's service runs under. */
    fun receiving(): Notification = Notification.Builder(app, CHANNEL_RECEIVING)
        .setSmallIcon(R.drawable.ic_cue_mark)
        .setContentTitle(app.getString(R.string.notify_receiving_title))
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .setCategory(Notification.CATEGORY_PROGRESS)
        .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_DEFERRED)
        .setContentIntent(PendingIntent.getActivity(app, 0,
            app.packageManager.getLaunchIntentForPackage(app.packageName), PendingIntent.FLAG_IMMUTABLE))
        .build()

    companion object {
        const val CHANNEL_REPLIES = "replies"
        const val CHANNEL_RECEIVING = "receiving"
        const val CHANNEL_REQUESTS = "requests"
        const val REPLY_ID = 1
        const val RECEIVING_ID = 2
        const val REQUEST_ID = 3
        private const val REQUEST_TEXT_CHARS = 280
    }
}
