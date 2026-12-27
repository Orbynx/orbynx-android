# Plan: one foreground service, and sessions without features

For `orbynx-android`. Written 2026-12-26. It was built and then reverted. On 2026-12-27, only the single `ForegroundService` (result 2) was built again, without `ServiceProvider`, `MacFeature` or changes to `MacSessions`.

This is a refactor. The messages, limits and timings that the Mac sees stay the same, so `orbynx-mac` and `orbynx-shared` don't change.

## 1. Result

1. `MacSessions` handles the connection with a Mac: who it is, the heartbeat, and many requests at once. It knows nothing about files, photos, texts or notifications.
2. One Android class, `ForegroundService`, replaces the abstract class and its seven subclasses. It handles only the lifecycle and the notification.
3. `ServiceProvider` creates every service and gives it what it needs. To add a service, add it there.
4. Each service has its own file in `background/services/`.
5. Two separate interfaces: `MacFeature` is what connected Macs can use, `BackgroundService` is work that runs by itself. A class implements only what it does.

## 2. Findings

| # | Today | Where | Why it is a problem |
|---|---|---|---|
| 1 | `MacSessions` has the work of every feature: 12 fields in `Session`, 15 of the 18 branches in `listen`, and 5 functions (`answerFiles`, `answerPhotos`, `sendFiles`, `answerNotifications`, `answerTexts`). | `MacSessions.kt`, 455 lines | Each new feature changes the class that also decides who is trusted. |
| 2 | Seven subclasses of `ForegroundService` differ only in `createService()`. `TransferForegroundService` also has the wake lock. | `ForegroundService.kt:137-175` | Android runs seven services where one is enough. The manifest repeats the same entry seven times. |
| 3 | All seven follow the same status and post the same notification (id 1). | `ForegroundService.kt:77-83` | Each change is posted seven times. |
| 4 | Six of the seven services take `MacSessions` and call the function made for them. | `BackgroundService.kt` | Services and sessions know each other, so neither can change alone. |
| 5 | A new feature touches `MacSessions` in three places, `BackgroundService.kt`, `ForegroundService.kt` in two places, the manifest and `OrbynxApplication`. | | Forgetting one of them shows only on a phone. |
| 6 | The queues of all sessions run on the main thread, because each Android service uses `MainScope`. Reading and encrypting do not. | `ForegroundService.kt:38` | Each part of a download waits for the screen's work. |
| 7 | `ForegroundServiceDeviceTest` waits for exactly 5 foreground services. There are 7 since photos and texts were added. | lines 168 and 195 | The test is out of date. It can pass only if it looks while they are still starting. |

## 3. Architecture today

```mermaid
flowchart TB
    Mac["Linked Mac"]
    Activity["MainActivity"]

    subgraph Android["7 Android services"]
        direction LR
        F1["Presence<br/>ForegroundService"]
        F2["Report<br/>ForegroundService"]
        F3["File<br/>ForegroundService"]
        F4["Photo<br/>ForegroundService"]
        F5["Transfer<br/>ForegroundService<br/>+ wake lock"]
        F6["Notification<br/>ForegroundService"]
        F7["Text<br/>ForegroundService"]
    end

    subgraph Background["BackgroundService.kt"]
        direction LR
        S1["Presence<br/>Service"]
        S2["Report<br/>Service"]
        S3["File<br/>Service"]
        S4["Photo<br/>Service"]
        S5["Transfer<br/>Service"]
        S6["Notification<br/>Service"]
        S7["Text<br/>Service"]
    end

    subgraph Sessions["MacSessions"]
        direction LR
        Core["Connection<br/>handshake, trust,<br/>heartbeat, registry"]
        Features["Features<br/>answerFiles, answerPhotos,<br/>sendFiles, answerTexts,<br/>answerNotifications"]
    end

    Announcer["PhoneAnnouncer"]
    Activity -->|startAll| Android
    F1 --> S1
    F2 --> S2
    F3 --> S3
    F4 --> S4
    F5 --> S5
    F6 --> S6
    F7 --> S7
    S1 --> Announcer
    Announcer -->|visitor| Core
    S2 -->|publish| Core
    S3 --> Features
    S4 --> Features
    S5 --> Features
    S6 --> Features
    S7 --> Features
    Mac <-->|Noise session| Core
```

## 4. Architecture after the change

```mermaid
flowchart TB
    Mac["Linked Mac"]
    Activity["MainActivity"]
    FS["ForegroundService<br/>one Android service<br/>lifecycle and notification"]
    Provider["ServiceProvider<br/>creates everything,<br/>injects what it needs"]

    N1["PresenceService"]

    subgraph Services["6 feature services"]
        direction TB
        N2["Report<br/>Service"]
        N3["File<br/>Service"]
        N4["Photo<br/>Service"]
        N5["Transfer<br/>Service"]
        N6["Notification<br/>Service"]
        N7["Text<br/>Service"]
    end

    Contract["MacFeature<br/>topics and request lines"]
    Work["BackgroundService<br/>run"]
    Sessions["MacSessions<br/>handshake, trust, heartbeat,<br/>queues, limits, routing"]
    Announcer["PhoneAnnouncer"]

    Activity -->|start| FS
    FS -->|gets the services| Provider
    FS -->|runs only| Work
    Provider -->|creates| N1
    Provider -->|creates| Services
    Provider -->|creates| Sessions
    N1 --> Announcer
    Announcer -->|visitor| Sessions
    Services -.->|implement| Contract
    N1 -.->|implements| Work
    N5 -.->|implements| Work
    N6 -.->|implements| Work
    Sessions -->|knows only| Contract
    Mac <-->|Noise session| Sessions
```

All services are in `background/services/`, one file each. The most important change is the direction of the arrows between services and sessions. Today a service calls `MacSessions`. After the change, a service only says what it can answer, and `MacSessions` calls it when a Mac asks. No service has a reference to `MacSessions`, a channel or a queue.

`MacSessions` and `ForegroundService` each know one interface and not the other: `MacSessions` never runs background work, and `ForegroundService` never sees a request.

## 5. One request, before and after

A Mac opens a folder.

Today, `MacSessions` has a queue and a function only for folders:

```mermaid
sequenceDiagram
    participant Mac
    participant MacSessions
    participant FileService
    participant PhoneFiles
    FileService->>MacSessions: answerFiles(list)
    Mac->>MacSessions: listFiles
    Note over MacSessions: LIST_FILES branch:<br/>check the page,<br/>fileRequests queue
    MacSessions->>PhoneFiles: list, through FileService
    PhoneFiles-->>MacSessions: files
    MacSessions-->>Mac: files
```

After the change, it finds the line that takes this type of message. The same code serves every feature:

```mermaid
sequenceDiagram
    participant Mac
    participant MacSessions
    participant FileService
    participant PhoneFiles
    Note over MacSessions,FileService: ServiceProvider gave MacSessions<br/>the lines of every feature
    Mac->>MacSessions: listFiles
    Note over MacSessions: Find the line for the type,<br/>check it, queue it
    MacSessions->>FileService: answer(request)
    FileService->>PhoneFiles: list(request)
    PhoneFiles-->>FileService: files
    FileService-->>MacSessions: files
    MacSessions-->>Mac: files
```

## 6. Who does what

| Responsibility | Today | After |
|---|---|---|
| Handshake, checking the key, refusing strangers | `MacSessions` | `MacSessions` |
| Heartbeat and 25 seconds of silence | `MacSessions` | `MacSessions` |
| One session for each Mac, `connected`, `unlink` | `MacSessions` | `MacSessions` |
| Subscriptions | `MacSessions` | `MacSessions` |
| Queues, workers and limits | `MacSessions`, written again for each feature | `MacSessions`, written once |
| Which messages a feature takes, how to check them, how many may be open | `MacSessions` | The service |
| Doing the work and making the answer | Split between `MacSessions` and the service | The service |
| Whether files are being sent | `MacSessions.isSending` | `TransferService.isSending` |
| Wake lock | `TransferForegroundService` | `TransferService` decides when. `ServiceProvider` injects the Android part. |
| Android lifecycle | Abstract class and 7 subclasses | `ForegroundService` |
| Notification | 7 times | Once |
| Creating services | 7 `createService()` | `ServiceProvider` |
| Running background work | 7 `BackgroundService`, of which 4 only wait for requests | `ForegroundService` runs the 3 that have work of their own |

## 7. The new types

**What a service offers to Macs** (`devices/session/MacFeature.kt`). It is next to `MacSessions`, so that `devices/` never imports `background/`.

```kotlin
/** What linked Macs can get from one feature. MacSessions checks, queues and answers by these rules. */
interface MacFeature {
    /** What Macs can subscribe to. Each flow starts with the current value and never fails. */
    val publishers: Map<Subscribe.Topic, Flow<PeerMessage>> get() = emptyMap()

    /** What Macs can ask for. */
    val lines: List<RequestLine> get() = emptyList()
}

/** Requests that wait for each other. Each session has its own. */
sealed interface RequestLine

/** One answer for each request, or none (`null`). */
class AnswerLine(
    val types: Set<ContentCase>,
    val whenFull: WhenFull,
    /** How many are answered at a time. */
    val workers: Int = 1,
    val isValid: (PeerMessage) -> Boolean = { true },
    val answer: suspend (PeerMessage) -> PeerMessage?,
) : RequestLine

/** An answer of many messages, which the Mac can cancel. Urgent requests have a line of their own. */
class StreamLine(
    val request: ContentCase,
    val cancel: ContentCase,
    val maxOpen: Int,
    /** Of a request, and of the message that cancels it. */
    val id: (PeerMessage) -> Int,
    val isUrgent: (PeerMessage) -> Boolean,
    val answer: (PeerMessage) -> Flow<PeerMessage>,
) : RequestLine

sealed interface WhenFull {
    /** The Mac's user has moved on from the oldest ones. */
    data class DropOldest(val capacity: Int) : WhenFull

    /** None may get lost, so one more is against the contract. */
    data class EndSession(val maxOpen: Int) : WhenFull
}
```

These two kinds of line cover everything that Macs ask for today:

| Service | Messages | Line | When full | At a time |
|---|---|---|---|---|
| `FileService` | `listFiles` | Answer | Drop the oldest, 8 | 1 |
| `PhotoService` | `listAlbums` | Answer | Drop the oldest, 8 | 1 |
| | `listPhotos` | Answer | Drop the oldest, 8 | 1 |
| | `loadThumbnail` | Answer, not checked further | End the session, 16 | 4 |
| `NotificationService` | `dismissNotifications`, `pressNotification`, `snoozeNotification`, `loadImage` | Answer, all in one line | End the session, 16 | 1 |
| `TextService` | `listConversations`, `listTexts`, `listContacts` | Answer, all in one line | Drop the oldest, 8 | 1 |
| | `markRead` | Answer, always `null` | Drop the oldest, 8 | 1 |
| | `sendText` | Answer | End the session, 16 | 1 |
| `TransferService` | `downloadFile`, `cancelDownload` | Stream | End the session, 16 | 1, and 1 urgent |
| `ReportService` | None, only the topics battery and screen time | | | |
| `PresenceService` | None | | | |

Each line keeps exactly the check that `listen` does today. The lists need `hasPage()`, the commands and texts `isValid`. `loadImage`, `loadThumbnail` and `downloadFile` have no check of their content, only the limit, and get none.

Each feature publishes in a coroutine of its own, as today. If all topics shared one, a slow battery message would hold up notifications.

`ping`, `subscribe` and `notLinked` stay in `MacSessions`. Any other type without a line ends the session, as now.

**Work that runs by itself** (`background/services/BackgroundService.kt`). It has nothing to do with `MacFeature`, and neither extends the other.

```kotlin
/** Work that goes on when the app is closed, whether or not a Mac asks for something. */
interface BackgroundService {
    /** Works until cancelled. Returns early only if it can't work at all. */
    suspend fun run()
}
```

**Which class implements what:**

| Class | `MacFeature` | `BackgroundService` | What `run()` does |
|---|---|---|---|
| `PresenceService` | | Yes | Announces the phone and answers visitors |
| `ReportService` | Yes | | |
| `FileService` | Yes | | |
| `PhotoService` | Yes | | |
| `TextService` | Yes | | |
| `TransferService` | Yes | Yes | Keeps the phone awake while files are sent |
| `NotificationService` | Yes | Yes | Asks the system for the listener again if it was dropped |

Two classes have both roles, because both sides share something: `TransferService` knows when it sends, and `NotificationService` works with the same `PhoneNotifications`.

```kotlin
/** Lists this phone's folders for the connected Macs that ask for them. */
class FileService(private val files: PhoneFiles) : MacFeature {
    override val lines = listOf(
        AnswerLine(
            types = setOf(ContentCase.LIST_FILES),
            whenFull = WhenFull.DropOldest(8),
            isValid = { it.listFiles.hasPage() },
        ) { withContext(Dispatchers.IO) { files.list(it.listFiles) } },
    )
}

/** Sends this phone's files to the connected Macs that download them. */
class TransferService(
    private val files: PhoneFiles,
    private val stayAwake: suspend () -> Unit,
) : MacFeature, BackgroundService {
    val isSending: Flow<Boolean> = /* counts the files being sent */
    override val lines = listOf(StreamLine(/* downloadFile, cancelDownload */))
    override suspend fun run() = isSending.collectLatest { if (it) stayAwake() }
}
```

**The provider** (`background/ServiceProvider.kt`):

```kotlin
/** Creates the services with what they need. To add one, write it in `services/` and add it to its list here. */
class ServiceProvider(app: OrbynxApplication) {
    // In both lists, so created once.
    private val transfers = TransferService(app.files, stayAwake = app::stayAwake)
    private val notifications = NotificationService(app.notifications)

    /** What connected Macs can use. For MacSessions. */
    private val features: List<MacFeature> = listOf(
        ReportService(app.batteryStatus(), app.screenTime.reports()),
        FileService(app.files),
        PhotoService(app.photos),
        TextService(app.texts),
        transfers,
        notifications,
    )

    val sessions = MacSessions(app.devices, ThisPhone(app)::describe, features) { visitor ->
        SecureChannel.respond(visitor, app.identity.loadOrCreate())
    }

    private val announcer = PhoneAnnouncer(/* as in OrbynxApplication today, with sessions::answer */)

    /** What runs by itself. For ForegroundService. */
    val backgroundServices: List<BackgroundService> = listOf(PresenceService(announcer), transfers, notifications)

    val isSending: Flow<Boolean> = transfers.isSending
}
```

- `OrbynxApplication` has it as `val services by lazy { ServiceProvider(this) }`. Creating it reads no key, file or database. It keeps the sources, such as `files` and `texts`, because the screens and the notification listener use them too.
- `sessions`, `announcer` and `reports` move from there to the provider. `OrbynxApplication` keeps `val sessions get() = services.sessions`, so `MainViewModel` doesn't change.
- It is written by hand. A library such as Hilt would be a new dependency for one list.
- `MacSessions` refuses to be created if two services take the same type or topic, so a mistake shows in a unit test.

**The foreground service.** It is the class of today without `abstract`, the factory method and the subclasses:

| Moment | What it does |
|---|---|
| `start(context)` | Replaces `startAll`. Called while the app is on screen. |
| `onStartCommand` | Shows the notification, then runs the `backgroundServices` of the provider, unless they run already. Returns `START_STICKY`. |
| Last Mac removed | Cancels the work and stops itself. |
| `onDestroy` | Cancels everything that is left. |

## 8. Folders

```
Today                                 After
background/                           background/
  BackgroundService.kt  (7 classes)     ForegroundService.kt   lifecycle, notification
  ForegroundService.kt  (8 classes)     ServiceProvider.kt     new
                                        WakeLock.kt            new, from TransferForegroundService
                                        services/              new
                                          BackgroundService.kt   the interface, only run()
                                          PresenceService.kt
                                          ReportService.kt
                                          FileService.kt
                                          PhotoService.kt
                                          TransferService.kt
                                          NotificationService.kt
                                          TextService.kt
devices/session/                      devices/session/
  MacSessions.kt        (455 lines)     MacSessions.kt         only the connection
  PhoneAnnouncer.kt                     MacFeature.kt          new: what services offer
                                        SessionQueues.kt       new: the lines of one session
                                        PhoneAnnouncer.kt
```

`AndroidManifest.xml` goes from seven entries to one, with the same type `connectedDevice`.

## 9. What must stay the same

Three rules from the user, checked against the code on 2026-12-26:

| Rule | How the plan keeps it |
|---|---|
| No protocol changes | Nothing in `communication/`, `../orbynx-shared` or `../orbynx-mac` changes. The 18 message types that a session accepts, their checks, limits, timings and the order of answers stay. |
| No unnecessary feature rewrites | `PhoneFiles`, `PhonePhotos`, `PhoneTexts`, `PhoneNotifications`, `PhoneScreenTime`, `PhoneBattery`, `PhoneAnnouncer`, `SecureChannel`, pairing, storage and the screens stay as they are. Services only pass calls on, as today. The code of the queues is moved, not written anew. |
| No breaking of existing behavior | The rules below, and the existing tests with their expectations unchanged (§11). |

**These files change, and no others in `main/`:** `background/`, `devices/session/MacSessions.kt` with its two new files, `app/OrbynxApplication.kt`, one name in `app/MainActivity.kt` (`startAll` becomes `start`), and the manifest.

**Differences that remain.** No Mac can see them:

- Android lists one running service for Orbynx, not seven.
- The queues run on IO threads, not the main thread. The features allow it: their work runs on IO or default threads today. `keepListening()` stays on the main thread.
- If a download is cancelled while the network is stuck, the wake lock ends when the message on its way has left or timed out (10 seconds). Today it ends a second after the cancel.
- If the announcement ends while a folder is being read, it starts again only after that.

These rules exist for a reason. All but the last three are covered by unit tests today and stay so. The last three are about Android itself, so only a device or emulator can show them.

- Nothing is answered before the key and the `hello` were checked.
- A slow answer never holds up the heartbeat or another line.
- A request outside the contract, or one too many, ends only that session.
- An open request stops counting **before** its answer is sent, because the Mac may use the place at once.
- A cancelled download, or a new subscription, stops between two messages, never during `send`: that would close the channel.
- An error in one session never ends another.
- `isSending` stays `true` for a second after the last file.
- `unlink` tells the Mac before it is removed.
- Starting the service again posts its notification again. `MainActivity` relies on that after the user allowed notifications.
- The service goes on if `PresenceService` can't read the identity, as six of the seven do today.
- The wake lock keeps its name, `orbynx:transfer`, which the device test looks for.

**One new rule.** The lines of a session now run inside the session, not in a separate service. A session must leave `connected` and close its connection as soon as the Mac is gone, and must not wait for a slow folder first. This needs a new test.

**Two rules go away.** "Requests wait until the service runs" and "`answer` and `publish` don't need each other" were necessary because seven services started separately. Now a session never exists without its services, and a Mac could never tell the difference.

## 10. Steps

Each step is one commit, builds, and passes the unit tests. The app works after each of them. Before each commit, `git diff` must show no change in `communication/` and in the features listed in §9.

1. **Split the files.** Move the seven services to `background/services/`, one file each. No other change.
2. **Provider and one foreground service.** Add `ServiceProvider` and `WakeLock`, make `ForegroundService` a normal class, and delete the subclasses and six manifest entries. The services still call `MacSessions` as today. Correct `ForegroundServiceDeviceTest` to expect one service.
3. **Lines in `MacSessions`.** Add `MacFeature` and `SessionQueues`, with tests for the new rule in §9 and for two features that take the same type. The old functions stay for now.
4. **Move the simple services:** reports, files, photos. Each becomes a `MacFeature` and is no longer a `BackgroundService`. Delete `answerFiles` and `answerPhotos`.
5. **Move notifications and texts.** Texts become only a `MacFeature`, notifications keep both roles. Delete `answerNotifications` and `answerTexts`.
6. **Move transfers**, with `isSending` and both roles. Delete `sendFiles`, `publish` and `forEachSession`.
7. **Documentation.** `AGENTS.md`: the layout in §6, the services and invariants in §8, and the decision below.
8. **Real phone.** See §11.

Steps 1 and 2 are useful without the others, so the work can stop after them.

## 11. Tests

Before the change, all 205 unit tests pass, 43 of them in `MacSessionsTest`.

- **`MacSessionsTest` is the proof that nothing changed.** All 43 tests stay, with the same real messages and the same expectations. Only their setup changes: 18 of them call a function that the plan removes, and give `MacSessions` a feature instead.
- **Three of those 18** also check that requests wait for a service that is not running: `aMacGetsTheFoldersItAsksFor`, `filesAreSentOneAfterTheOther` and `theHeartbeatDoesNotNeedThePublisher`. Only that part goes, because it can't happen any more. `aSlowFolderDoesNotHoldUpTheHeartbeat` keeps its check that the newest 8 are answered.
- **A test that has to expect something else is a stop.** Then the refactor changed behavior, and the user decides.
- **One test for each service:** it takes the right messages, refuses invalid ones, and returns the right answer.
- **All features together:** notifications arrive while a battery message is stuck in its feature, and each of the 15 types that a Mac can send to a feature has exactly one line, with the limits of §7.
- **`TransferServiceTest`:** `isSending` with the times of `itTellsWhetherFilesAreBeingSent`, and the wake lock ending after the last file.
- **`ForegroundServiceDeviceTest`** on an emulator: one service, one notification, a download with the app closed, stopping after the last Mac was removed, and starting again.
- **By hand on the CPH2603 with the Mac app:** each feature once with the app closed, a download with the screen off, and removing the Mac. The release build too, because it is shrunk.

## 12. Risks

| Risk | What we do |
|---|---|
| A limit or order changes by accident while the queues move. | Step 3 tests the lines before any service uses them. Services move in three separate steps. |
| Work moves from the main thread to IO threads. | Checked: the features already work on IO or default threads, and receivers are still called on the main thread. |
| The provider can't be created in a JVM test, so a wrong list shows only on a device. | The unit test creates the features with fake sources. `ForegroundServiceDeviceTest` creates the real provider. |
| All work depends on one Android service. | Nothing is lost: all seven already share one process, and the system ends processes, not single services. |

## 13. Decisions

Number 3 is decided. The others need approval.

| # | Decision | Choice | Why |
|---|---|---|---|
| 1 | How services and sessions meet | Services declare lines, and `MacSessions` runs them | Queues and limits stay in one place. The alternative is that each service has its own queues, which would spread the concurrency over seven files. |
| 2 | The factory method (`createService`), decided on 2026-12-23 | Replaced by `ServiceProvider` | It is the reason for the seven subclasses. |
| 3 | One interface or two | `MacFeature` and `BackgroundService` stay separate, decided by the user on 2026-12-26 | A capability for Macs and work that runs by itself are different responsibilities. |
| 4 | A folder below `background/` | `background/services/` | `AGENTS.md` allows folders only below `devices/` today, so that rule changes. |
