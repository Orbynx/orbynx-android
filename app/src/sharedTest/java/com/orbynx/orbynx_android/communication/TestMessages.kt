package com.orbynx.orbynx_android.communication

import com.google.protobuf.ByteString
import com.orbynx.protocol.AlbumList
import com.orbynx.protocol.AlbumListRequest
import com.orbynx.protocol.BatteryStatus
import com.orbynx.protocol.CallAction
import com.orbynx.protocol.CallList
import com.orbynx.protocol.CallListRequest
import com.orbynx.protocol.CallRecord
import com.orbynx.protocol.ContactList
import com.orbynx.protocol.ContactListRequest
import com.orbynx.protocol.Conversation
import com.orbynx.protocol.ConversationKt
import com.orbynx.protocol.ConversationList
import com.orbynx.protocol.ConversationListRequest
import com.orbynx.protocol.DeviceDescription
import com.orbynx.protocol.DismissNotifications
import com.orbynx.protocol.ComputerState
import com.orbynx.protocol.FileData
import com.orbynx.protocol.FileDownloadFailure
import com.orbynx.protocol.FileDownloadRequest
import com.orbynx.protocol.FileEntry
import com.orbynx.protocol.FileList
import com.orbynx.protocol.FileListFailure
import com.orbynx.protocol.FileListRequest
import com.orbynx.protocol.FileStart
import com.orbynx.protocol.ImageRequest
import com.orbynx.protocol.MarkReadRequest
import com.orbynx.protocol.MirrorVideoKt
import com.orbynx.protocol.PressKey
import com.orbynx.protocol.TouchScreen
import com.orbynx.protocol.NotificationImage
import com.orbynx.protocol.NotificationResult
import com.orbynx.protocol.NotificationSync
import com.orbynx.protocol.PageRequest
import com.orbynx.protocol.PairReject
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PhoneContact
import com.orbynx.protocol.PhoneNotification
import com.orbynx.protocol.PhoneNotificationKt
import com.orbynx.protocol.Photo
import com.orbynx.protocol.PhotoAlbum
import com.orbynx.protocol.PhotoList
import com.orbynx.protocol.PhotoListRequest
import com.orbynx.protocol.PressNotification
import com.orbynx.protocol.ScreenTime
import com.orbynx.protocol.ScreenTimeKt
import com.orbynx.protocol.SendTextRequest
import com.orbynx.protocol.SendTextResult
import com.orbynx.protocol.SnoozeNotification
import com.orbynx.protocol.Subscribe
import com.orbynx.protocol.TextList
import com.orbynx.protocol.TextListRequest
import com.orbynx.protocol.TextMessage
import com.orbynx.protocol.Thumbnail
import com.orbynx.protocol.ThumbnailRequest
import com.orbynx.protocol.albumList
import com.orbynx.protocol.albumListRequest
import com.orbynx.protocol.batteryStatus
import com.orbynx.protocol.cancelDownload
import com.orbynx.protocol.callListRequest
import com.orbynx.protocol.callRecord
import com.orbynx.protocol.changeCallAudio
import com.orbynx.protocol.contactList
import com.orbynx.protocol.controlCall
import com.orbynx.protocol.placeCall
import com.orbynx.protocol.contactListRequest
import com.orbynx.protocol.conversation
import com.orbynx.protocol.conversationList
import com.orbynx.protocol.conversationListRequest
import com.orbynx.protocol.deviceDescription
import com.orbynx.protocol.dismissNotifications
import com.orbynx.protocol.empty
import com.orbynx.protocol.computerState
import com.orbynx.protocol.fileData
import com.orbynx.protocol.fileDownloadFailure
import com.orbynx.protocol.fileDownloadRequest
import com.orbynx.protocol.fileEnd
import com.orbynx.protocol.fileEntry
import com.orbynx.protocol.fileList
import com.orbynx.protocol.fileListFailure
import com.orbynx.protocol.fileListRequest
import com.orbynx.protocol.fileStart
import com.orbynx.protocol.imageRequest
import com.orbynx.protocol.markReadRequest
import com.orbynx.protocol.mirrorFrameReceived
import com.orbynx.protocol.mirrorVideo
import com.orbynx.protocol.pressKey
import com.orbynx.protocol.notificationImage
import com.orbynx.protocol.notificationResult
import com.orbynx.protocol.notificationSync
import com.orbynx.protocol.notificationsRemoved
import com.orbynx.protocol.pageRequest
import com.orbynx.protocol.pairReject
import com.orbynx.protocol.pairRequest
import com.orbynx.protocol.peerMessage
import com.orbynx.protocol.phoneContact
import com.orbynx.protocol.photo
import com.orbynx.protocol.photoAlbum
import com.orbynx.protocol.photoList
import com.orbynx.protocol.photoListRequest
import com.orbynx.protocol.pressNotification
import com.orbynx.protocol.sendTextRequest
import com.orbynx.protocol.sendTextResult
import com.orbynx.protocol.startMirror
import com.orbynx.protocol.stopMirror
import com.orbynx.protocol.touchScreen
import com.orbynx.protocol.typeText
import com.orbynx.protocol.snoozeNotification
import com.orbynx.protocol.subscribe
import com.orbynx.protocol.textList
import com.orbynx.protocol.textListRequest
import com.orbynx.protocol.textMessage
import com.orbynx.protocol.thumbnail
import com.orbynx.protocol.thumbnailRequest
import java.util.UUID

// Short ways to make and read messages, for the unit tests and the device tests.

fun deviceDescription(id: String, name: String, model: String, os: String, kind: DeviceDescription.Kind): DeviceDescription = deviceDescription {
    this.id = id
    this.name = name
    this.model = model
    this.os = os
    this.kind = kind
}

fun pageRequest(limit: Int, cursor: String? = null): PageRequest = pageRequest {
    this.limit = limit
    cursor?.let { this.cursor = it }
}

fun batteryStatus(level: Int, state: BatteryStatus.State, source: BatteryStatus.Source = BatteryStatus.Source.SOURCE_UNSPECIFIED): BatteryStatus = batteryStatus {
    this.level = level
    this.state = state
    this.source = source
}

fun fileListRequest(id: Int, path: String, page: PageRequest): FileListRequest = fileListRequest {
    this.id = id
    this.path = path
    this.page = page
}

fun fileList(id: Int, page: Page<FileEntry>): FileList = fileList {
    this.id = id
    items += page.items
    page.next?.let { next = it }
    total = page.total
}

val FileList.page: Page<FileEntry> get() = Page(itemsList, if (hasNext()) next else null, total)

fun fileEntry(name: String, kind: FileEntry.Kind, modified: Long, size: Long? = null, type: String? = null, items: Int? = null): FileEntry = fileEntry {
    this.name = name
    this.kind = kind
    this.modified = modified
    size?.let { this.size = it }
    type?.let { this.type = it }
    items?.let { this.items = it }
}

fun fileListFailure(id: Int, reason: FileListFailure.Reason): FileListFailure = fileListFailure {
    this.id = id
    this.reason = reason
}

fun fileDownloadRequest(id: Int, path: String, offset: Long = 0, urgent: Boolean = false): FileDownloadRequest = fileDownloadRequest {
    this.id = id
    this.path = path
    this.offset = offset
    this.urgent = urgent
}

fun fileStart(id: Int, size: Long, modified: Long): FileStart = fileStart {
    this.id = id
    this.size = size
    this.modified = modified
}

fun fileData(id: Int, content: ByteArray): FileData = fileData {
    this.id = id
    this.content = ByteString.copyFrom(content)
}

fun fileDownloadFailure(id: Int, reason: FileDownloadFailure.Reason): FileDownloadFailure = fileDownloadFailure {
    this.id = id
    this.reason = reason
}

fun photoListRequest(id: Int, page: PageRequest, album: String? = null): PhotoListRequest = photoListRequest {
    this.id = id
    this.page = page
    album?.let { this.album = it }
}

fun photoList(id: Int, page: Page<Photo>): PhotoList = photoList {
    this.id = id
    items += page.items
    page.next?.let { next = it }
    total = page.total
}

val PhotoList.page: Page<Photo> get() = Page(itemsList, if (hasNext()) next else null, total)

fun photo(id: String, path: String, taken: Long, size: Long, type: String? = null, width: Int? = null, height: Int? = null): Photo = photo {
    this.id = id
    this.path = path
    this.taken = taken
    this.size = size
    type?.let { this.type = it }
    width?.let { this.width = it }
    height?.let { this.height = it }
}

fun albumListRequest(id: Int, page: PageRequest): AlbumListRequest = albumListRequest {
    this.id = id
    this.page = page
}

fun albumList(id: Int, page: Page<PhotoAlbum>): AlbumList = albumList {
    this.id = id
    items += page.items
    page.next?.let { next = it }
    total = page.total
}

val AlbumList.page: Page<PhotoAlbum> get() = Page(itemsList, if (hasNext()) next else null, total)

fun photoAlbum(id: String, name: String, kind: PhotoAlbum.Kind, count: Int, cover: Photo? = null): PhotoAlbum = photoAlbum {
    this.id = id
    this.name = name
    this.kind = kind
    this.count = count
    cover?.let { this.cover = it }
}

fun thumbnailRequest(id: Int, photo: String): ThumbnailRequest = thumbnailRequest {
    this.id = id
    this.photo = photo
}

fun thumbnail(id: Int, jpeg: ByteArray): Thumbnail = thumbnail {
    this.id = id
    this.jpeg = ByteString.copyFrom(jpeg)
}

fun notificationSync(access: Boolean, ids: List<String>): NotificationSync = notificationSync {
    this.access = access
    this.ids += ids
}

fun notificationApp(id: String, name: String, icon: String? = null): PhoneNotification.App = PhoneNotificationKt.app {
    this.id = id
    this.name = name
    icon?.let { this.icon = it }
}

fun chatMessage(sender: String?, text: String, time: Long, mine: Boolean): PhoneNotification.Message = PhoneNotificationKt.message {
    sender?.let { this.sender = it }
    this.text = text
    this.time = time
    this.mine = mine
}

fun notificationAction(id: Int, title: String, kind: PhoneNotification.Action.Kind, choices: List<String> = emptyList()): PhoneNotification.Action = PhoneNotificationKt.action {
    this.id = id
    this.title = title
    this.kind = kind
    this.choices += choices
}

fun screenTimeApp(id: String, name: String, seconds: Int): ScreenTime.App = ScreenTimeKt.app {
    this.id = id
    this.name = name
    this.seconds = seconds
}

fun dismissNotifications(request: Int, ids: List<String>): DismissNotifications = dismissNotifications {
    this.request = request
    this.ids += ids
}

fun pressNotification(request: Int, id: String, revision: String, action: Int, text: String? = null): PressNotification = pressNotification {
    this.request = request
    this.id = id
    this.revision = revision
    this.action = action
    text?.let { this.text = it }
}

fun snoozeNotification(request: Int, id: String, minutes: Int): SnoozeNotification = snoozeNotification {
    this.request = request
    this.id = id
    this.minutes = minutes
}

fun notificationResult(request: Int, failure: NotificationResult.Failure? = null): NotificationResult = notificationResult {
    this.request = request
    failure?.let { this.failure = it }
}

val NotificationResult.failureOrNull: NotificationResult.Failure? get() = if (hasFailure()) failure else null

fun imageRequest(id: String): ImageRequest = imageRequest {
    this.id = id
}

fun notificationImage(id: String, png: ByteArray? = null): NotificationImage = notificationImage {
    this.id = id
    png?.let { this.png = ByteString.copyFrom(it) }
}

fun conversationListRequest(id: Int, page: PageRequest, query: String? = null): ConversationListRequest = conversationListRequest {
    this.id = id
    this.page = page
    query?.let { this.query = it }
}

fun conversationList(id: Int, page: Page<Conversation>): ConversationList = conversationList {
    this.id = id
    items += page.items
    page.next?.let { next = it }
    total = page.total
}

val ConversationList.page: Page<Conversation> get() = Page(itemsList, if (hasNext()) next else null, total)

fun conversation(id: String, recipients: List<Conversation.Recipient>, text: TextMessage, unread: Int, canReply: Boolean): Conversation = conversation {
    this.id = id
    this.recipients += recipients
    this.text = text
    this.unread = unread
    this.canReply = canReply
}

fun recipient(number: String, name: String? = null): Conversation.Recipient = ConversationKt.recipient {
    this.number = number
    name?.let { this.name = it }
}

fun textListRequest(id: Int, conversation: String, page: PageRequest): TextListRequest = textListRequest {
    this.id = id
    this.conversation = conversation
    this.page = page
}

fun textList(id: Int, page: Page<TextMessage>): TextList = textList {
    this.id = id
    items += page.items
    page.next?.let { next = it }
    total = page.total
}

val TextList.page: Page<TextMessage> get() = Page(itemsList, if (hasNext()) next else null, total)

fun textMessage(id: String, text: String, time: Long, mine: Boolean, state: TextMessage.State = TextMessage.State.STATE_UNSPECIFIED): TextMessage = textMessage {
    this.id = id
    this.text = text
    this.time = time
    this.mine = mine
    this.state = state
}

fun contactListRequest(id: Int, page: PageRequest, query: String? = null): ContactListRequest = contactListRequest {
    this.id = id
    this.page = page
    query?.let { this.query = it }
}

fun contactList(id: Int, page: Page<PhoneContact>): ContactList = contactList {
    this.id = id
    items += page.items
    page.next?.let { next = it }
    total = page.total
}

val ContactList.page: Page<PhoneContact> get() = Page(itemsList, if (hasNext()) next else null, total)

fun phoneContact(name: String, number: String, type: String? = null): PhoneContact = phoneContact {
    this.name = name
    this.number = number
    type?.let { this.type = it }
}

fun sendTextRequest(request: Int, to: String, text: String): SendTextRequest = sendTextRequest {
    this.request = request
    this.to = to
    this.text = text
}

fun sendTextResult(request: Int, conversation: String? = null, failure: SendTextResult.Failure? = null): SendTextResult = sendTextResult {
    this.request = request
    conversation?.let { this.conversation = it }
    failure?.let { this.failure = it }
}

fun markReadRequest(conversation: String, text: String): MarkReadRequest = markReadRequest {
    this.conversation = conversation
    this.text = text
}

// Whole messages, for those with little or nothing in them.

val PAIR_CONFIRM = peerMessage { pairConfirm = empty { } }
val PAIR_ACCEPT = peerMessage { pairAccept = empty { } }
val PAIR_STORED = peerMessage { pairStored = empty { } }
val PING = peerMessage { ping = empty { } }
val PONG = peerMessage { pong = empty { } }
val NOT_LINKED = peerMessage { notLinked = empty { } }

fun pairRequested(session: UUID, phone: DeviceDescription): PeerMessage = peerMessage {
    pairRequest = pairRequest {
        sessionId = session.toString()
        device = phone
    }
}

fun pairRejected(why: PairReject.Reason): PeerMessage = peerMessage { pairReject = pairReject { reason = why } }

fun subscribed(vararg topics: Subscribe.Topic): PeerMessage = peerMessage { subscribe = subscribe { this.topics += topics.toList() } }

fun fileEnded(file: Int): PeerMessage = peerMessage { fileEnd = fileEnd { id = file } }

fun downloadCancelled(file: Int): PeerMessage = peerMessage { cancelDownload = cancelDownload { id = file } }

fun notificationsRemoved(gone: List<String>): PeerMessage = peerMessage { notificationsRemoved = notificationsRemoved { ids += gone } }

fun mirrorStarted(request: Int): PeerMessage = peerMessage { startMirror = startMirror { id = request } }

fun mirrorStopped(request: Int): PeerMessage = peerMessage { stopMirror = stopMirror { id = request } }

fun mirrorFrameReceived(request: Int, frame: Int, needsKey: Boolean = false): PeerMessage = peerMessage {
    mirrorFrameReceived = mirrorFrameReceived {
        id = request
        number = frame
        this.needsKey = needsKey
    }
}

/** @param hole left, top, width and height. */
fun mirrorVideo(request: Int, width: Int, height: Int, parameters: ByteArray, cornerRadius: Int = 0, hole: List<Int>? = null): PeerMessage =
    peerMessage {
        mirrorVideo = mirrorVideo {
            id = request
            this.width = width
            this.height = height
            this.parameters = ByteString.copyFrom(parameters)
            this.cornerRadius = cornerRadius
            if (hole != null) cutouts += MirrorVideoKt.cutout {
                left = hole[0]
                top = hole[1]
                this.width = hole[2]
                this.height = hole[3]
            }
        }
    }

fun touch(screen: Int, phase: TouchScreen.Phase, x: Int, y: Int, time: Long, width: Int = 864, height: Int = 1920): PeerMessage = peerMessage {
    touchScreen = touchScreen {
        id = screen
        this.phase = phase
        this.x = x
        this.y = y
        this.width = width
        this.height = height
        this.time = time
    }
}

fun keyPressed(screen: Int, key: PressKey.Key): PeerMessage = peerMessage {
    pressKey = pressKey {
        id = screen
        this.key = key
    }
}

fun typed(screen: Int, text: String): PeerMessage = peerMessage {
    typeText = typeText {
        id = screen
        this.text = text
    }
}

fun callListRequest(id: Int, page: PageRequest, query: String? = null, missed: Boolean = false): CallListRequest = callListRequest {
    this.id = id
    this.page = page
    query?.let { this.query = it }
    this.missed = missed
}

val CallList.page: Page<CallRecord> get() = Page(itemsList, if (hasNext()) next else null, total)

fun callRecord(id: String, kind: CallRecord.Kind, time: Long, seconds: Int = 0, number: String? = null, name: String? = null): CallRecord = callRecord {
    this.id = id
    this.kind = kind
    this.time = time
    this.seconds = seconds
    number?.let { this.number = it }
    name?.let { this.name = it }
}

fun callPlaced(request: Int, to: String): PeerMessage = peerMessage {
    placeCall = placeCall {
        this.request = request
        this.to = to
    }
}

fun callControlled(request: Int, call: String, action: CallAction): PeerMessage = peerMessage {
    controlCall = controlCall {
        this.request = request
        this.call = call
        this.action = action
    }
}

fun callAudioChanged(request: Int, muted: Boolean? = null, device: String? = null): PeerMessage = peerMessage {
    changeCallAudio = changeCallAudio {
        this.request = request
        muted?.let { this.muted = it }
        device?.let { this.device = it }
    }
}

/** What a Mac says about itself. */
val COMPUTER: ComputerState = computerState {
    access = true
    sharesFiles = true
    battery = batteryStatus(82, BatteryStatus.State.STATE_CHARGING, BatteryStatus.Source.SOURCE_AC)
    storageSize = 994_662_584_320
    storageFree = 412_316_860_416
    memorySize = 38_654_705_664
    memoryUsed = 21_474_836_480
    processorLoad = 0
    uptime = 356_400
    processor = "Apple M4 Pro"
    product = "MacBook Pro (14-inch, 2024)"
}
