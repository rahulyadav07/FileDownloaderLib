# Downloader: an Android File Downloader Library

![Android](https://img.shields.io/badge/Android-minSdk%2024%20·%20targetSdk%2036-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.0.21-7F52FF?logo=kotlin&logoColor=white)
![OkHttp](https://img.shields.io/badge/OkHttp-4.12-blue)
![Room](https://img.shields.io/badge/Room-2.6.1-orange)
![WorkManager](https://img.shields.io/badge/WorkManager-2.10-yellow)

An embeddable Android library (`:downloaderlib`) plus a Jetpack Compose sample app (`:app`) for downloading files from a few KB
to several GB over HTTP(S). The library resumes after network loss, process death and reboot. It exposes state as `Flow`
and never reports a corrupt file as complete.

> **Design goal:** never report a corrupt file as complete. Resume correctly after any kind of interruption, follow modern
> background-execution rules, and give other teams a small, stable API.

This README is both the **user guide** and the **system design document** for the project. Its design follows
[Q1. Design a File Downloader Library](https://github.com/rahulyadav07/FAANG-Android-System-Design/blob/main/01-library-sdk/Q01-file-downloader-library.md).

---

## Table of Contents
- [Project Structure](#project-structure)
- [Quick Start](#quick-start)
- [A. Problem Understanding](#a-problem-understanding)
- [B. Requirements](#b-requirements)
- [C. High-Level Architecture](#c-high-level-architecture)
- [D. Android-Specific Architecture](#d-android-specific-architecture)
- [E. Internal Component Design](#e-internal-component-design)
- [F. Data and Storage Design](#f-data-and-storage-design)
- [G. Concurrency and Threading](#g-concurrency-and-threading)
- [H. Network and Backend Communication](#h-network-and-backend-communication)
- [I. Failure Scenarios](#i-failure-scenarios)
- [J. Performance and Optimization](#j-performance-and-optimization)
- [K. Trade-offs](#k-trade-offs)
- [L. Design Q&A](#l-design-qa)
- [M. Senior vs. Staff vs. Principal Expectations](#m-senior-vs-staff-vs-principal-expectations)
- [N. Testing Strategy](#n-testing-strategy)
- [O. Production-Readiness Checklist](#o-production-readiness-checklist-reusable--configurable--testable--backward-compatible)
- [P. References](#p-references)

---

## Project Structure

```
Downloader/
├── app/                                   Sample app: Jetpack Compose + MVI, manual DI
│   └── src/main/java/com/rahul/downloader/
│       ├── DownloaderApp.kt               Application; owns the lazy AppContainer
│       ├── MainActivity.kt
│       ├── core/mvi/MviViewModel.kt       State / Intent / Effect base ViewModel
│       ├── di/AppContainer.kt             Manual DI; gets Downloader from DownloaderRegistry
│       ├── data/DownloadRepository.kt     App-side boundary over the library
│       ├── feature/downloads/             Contract, Reducer, ViewModel, UiMapper, Validator, Screen
│       └── ui/theme/
│
└── downloaderlib/                         The library (AAR), explicit API mode
    ├── schemas/                           Exported Room schemas (migration testing)
    └── src/main/java/com/rahul/downloaderlib/
        ├── Downloader.kt                  Public facade + Builder + ConfigProvider
        ├── DownloaderRegistry.kt          One engine per process
        ├── DownloadRequest.kt             Request builder, Priority, NetworkPolicy, Checksum…
        ├── Destination.kt · DownloadState.kt · DownloadInfo.kt · DownloadId.kt · DownloadError.kt
        ├── HttpTransport.kt · UrlResolver.kt · DownloadInterceptor.kt · PostProcessor.kt
        ├── RetryPolicy.kt · ExponentialBackoff.kt · NotificationProvider.kt · DownloadEventListener.kt
        ├── core/        DownloaderImpl, DownloadEngine, DownloadTask, StateMachine, Reconciler,
        │                ProgressTracker, StateAggregator, SegmentPlanner, ErrorCodes, Mappers, DrainOutcome
        ├── io/          FileSink, IntegrityVerifier, FilePublisher, DownloaderFileProvider
        ├── network/     OkHttpTransport, InterceptingTransport, NetworkMonitor, HttpHeaders
        ├── notification/ DefaultNotificationProvider, NotificationIds
        ├── store/       DownloaderDatabase, DownloadDao, DownloadEntity, DownloadStore, Converters
        └── work/        ExecutionHost, WorkManagerHost, DownloadDrainWorker, DownloadJobService, UserInitiatedJobs
```

## Quick Start

**1. Add the module**
```kotlin
// settings.gradle.kts
include(":downloaderlib")

// app/build.gradle.kts
dependencies { implementation(project(":downloaderlib")) }
```

**2. Build one engine per process** (sample: `app/.../di/AppContainer.kt`)
```kotlin
val downloader: Downloader = DownloaderRegistry.getOrInit(appContext) {
    Downloader.Builder(appContext)
        .maxConcurrent(3)
        // .transport(OkHttpTransport(myOkHttpClient))
        // .urlResolver(mySignedUrlResolver)
        // .retryPolicy(ExponentialBackoff())
        .build()
}
```

**3. Enqueue and observe**
```kotlin
val id = downloader.enqueue(
    DownloadRequest.Builder(url, Destination.AppFiles("downloads/video.mp4"))
        .tag("app:user-downloads")
        .dedupeKey(url)                          // two taps → one download
        .networkPolicy(NetworkPolicy.UNMETERED)  // Wi-Fi only
        .visibility(Visibility.USER_VISIBLE)
        .build()
)

downloader.observeByTag("app:user-downloads").collect { list -> /* render */ }
downloader.pause(id); downloader.resume(id); downloader.cancel(id); downloader.retry(id); downloader.delete(id)
```

**4. Build and test**
```bash
./gradlew :app:installDebug            # run the sample app
./gradlew test                         # JVM unit tests (app + library)
```

---

## A. Problem Understanding

### The problem
Build an embeddable Android library (an AAR) that app teams use to download files from a few KB to several GB over HTTP(S).
It must be **reliable** (resume after network loss, process death, and reboot), **observable** (progress and state as `Flow`),
**resource-aware** (battery, data, storage), and **compliant** with Android's background-execution and storage rules.

### Who the users are
1. **Library consumers** (app engineers) care about API ergonomics, configurability, testability, and binary stability.
2. **End users** care about accurate progress, a working pause/resume, not burning mobile data, and not draining the battery.

### Representative use cases
| Use case | Size | Initiated by | Visibility |
|---|---|---|---|
| Course video for offline viewing | 300 MB – 3 GB | User | Notification with progress |
| PDF / attachment | 100 KB – 20 MB | User | In-app progress only |
| ML model / asset pack | 10–200 MB | App (prefetch) | Silent; Wi-Fi + charging |
| Podcast episode auto-download | 30–150 MB | Schedule | Silent / low-priority notification |

### Assumptions (say these out loud)
- HTTP(S) GET from a CDN. Large files *usually* support `Range`, but the design must cope when they don't.
- Files up to ~4 GB, so every offset is a `Long`. Up to a few thousand queued items. Two to four run concurrently.
- `targetSdk` is the latest (35/36), so foreground-service types, Android 15 `dataSync` time limits, and `POST_NOTIFICATIONS` all apply.
- Some downloads need auth headers that expire, or pre-signed URLs that expire.

### Clarifying questions (and why each one changes the design)
| Question | Why it matters |
|---|---|
| Max file size? Typical size? | Drives segmented downloads, disk preallocation, and `Long` offsets |
| Must downloads continue after the user leaves the app or the process is killed? | Decides whether you need WorkManager / user-initiated jobs / FGS, or just an in-process coroutine |
| User-initiated or silent prefetch? | User-initiated → notification plus a UIDT job or FGS. Prefetch → constrained WorkManager |
| Where do files land: app-private or the shared Downloads folder? | Scoped storage: app-specific dirs vs. `MediaStore.Downloads` |
| Do servers support `Range`, strong `ETag`s, and checksums? | Resume strategy and integrity guarantees |
| How does auth work: headers, short-lived tokens, signed URLs? | Needs a URL/credential refresh hook |
| Wi-Fi-only? Per download or a global setting? | Network policy and constraints |
| Must files be encrypted at rest? | Streaming encryption in the write path |
| Who owns the notification UI? | Pluggable `NotificationProvider` |
| Multiple processes in the app? | Single-process engine ownership |

---

## B. Requirements

### Functional
1. **Enqueue** a download with URL, destination, headers, priority, network policy, optional checksum, tag, and dedupe key.
2. **Observe** state and progress per id and per tag (`Flow`).
3. **Pause / resume / cancel / retry**. Cancel deletes partial bytes by default.
4. **Resume automatically** after network loss, process death, and reboot, continuing from the last durable byte.
5. **Deduplicate** identical requests, so two taps produce one download.
6. **Verify integrity** (size, plus SHA-256 when provided) before reporting `Completed`.
7. **Optional notifications** with pause/cancel actions.
8. **Query and clean up**: list by tag or status, prune old completed records, enforce a cache quota.

### Non-functional (make them measurable)
| NFR | Target |
|---|---|
| Correctness | A file reported `Completed` is never corrupt (0 tolerance). The completion event fires exactly once per download |
| Durability | No more than ~2 s or 4 MB of progress lost on a crash |
| Memory | O(buffer) per active download, under 1 MB total for 4 concurrent. Never buffers the whole body |
| Main thread | Zero disk or network I/O (StrictMode-clean) |
| DB write rate | At most ~1 checkpoint/sec/download |
| Battery and data | Honors metered/roaming/low-battery policy. No polling. No wakelocks outside WorkManager or a job |
| API stability | Binary-compatible within a major version. Kotlin-first and Java-usable |
| Footprint | Core AAR depends only on OkHttp, Room, and WorkManager, and each is replaceable |

### Out of scope
P2P/torrent and FTP. **HLS/DASH segment downloads** (delegate those to Media3's `DownloadService`). DRM license management.
Server/CDN design beyond the client contract.

---

## C. High-Level Architecture

```
┌───────────────────────────────── :app (sample) ─────────────────────────────────┐
│  DownloadsScreen ──► DownloadsViewModel (MVI) ──► DownloadRepository ──► Downloader │
└──────────────────────────────────────────────┬──────────────────────────────────┘
                                               │ enqueue / pause / observe
┌──────────────────────────────── :downloaderlib ────────────────────────────────┐
│                                                                                  │
│  DownloaderImpl (facade)                                                         │
│     │ write intent (row)                        ▲ Flow<DownloadInfo>             │
│     ▼                                           │                                │
│  DownloadStore (Room, SSOT) ◄───────────── StateAggregator                       │
│     ▲   ▲  claim / checkpoint / CAS              (DB state ⊕ live in-memory      │
│     │   │                                         progress, throttled)           │
│     │   └────────────── DownloadEngine ─────────► DownloadTask (one per active)  │
│     │                   • Semaphore(maxConcurrent)   ├─ SegmentPlanner           │
│     │                   • priority claim from DB     ├─ HttpTransport ──► OkHttp │
│     │                   • retry timers               ├─ FileSink (.part, fsync)  │
│     │                   • cancellation               ├─ ProgressTracker          │
│     │                                                └─ IntegrityVerifier        │
│  Reconciler (on init: orphaned RUNNING → QUEUED, fix offsets, purge orphans)     │
│                                                                                  │
│  NetworkMonitor (ConnectivityManager.NetworkCallback)                            │
│  ExecutionHost ──► WorkManager "drain" worker  |  UIDT JobService (API 34+)      │
│  NotificationProvider (optional module)   EventListener (metrics hook)           │
└──────────────────────────────────────────────────────────────────────────────────┘
            │ HTTPS: Range / If-Range / ETag                    │ bytes
            ▼                                                    ▼
      CDN / Origin                         noBackupFilesDir/.part → final file / MediaStore
```

### Component responsibilities
| Component | Responsibility | Why it exists separately |
|---|---|---|
| `DownloaderImpl` | Public facade. Validates input, writes intent rows, wakes the engine | Small API surface. Internals can change freely |
| `DownloadStore` (Room) | **Single source of truth** for intent and durable progress | Survives process death. Queryable by tag and status |
| `DownloadEngine` | Claims runnable rows, enforces concurrency, runs tasks, schedules retries | One place for scheduling policy |
| `DownloadTask` | Executes one download: HTTP, resume, write, checkpoint | Unit-testable with a fake transport |
| `HttpTransport` | Abstraction over OkHttp | Testability. Consumers can supply their own stack |
| `FileSink` | Temp file I/O, `fsync`, truncate, preallocation | Isolates filesystem semantics |
| `ProgressTracker` | High-frequency progress in memory, throttled emission, checkpoint cadence | Keeps the DB out of the hot path |
| `IntegrityVerifier` | Size and hash check before publish | The "never report corrupt" guarantee |
| `Reconciler` | Repairs state after crashes, reboots, or cleared storage | Makes recovery explicit and testable |
| `NetworkMonitor` | Current network capabilities as a `StateFlow` | Policy gating (metered, roaming) |
| `ExecutionHost` | Keeps the process alive / wakes it for pending work | Abstracts WorkManager vs. JobScheduler vs. FGS |

### Data flow
**Enqueue:** `enqueue()` → validate → `INSERT ... ON CONFLICT(dedupe_key) DO NOTHING` → return the existing or new id →
`engine.wake()` if the process is alive → `ExecutionHost.ensureScheduled(constraints)` so the work still happens if the process dies now.

**Execute:** the engine acquires a permit → atomically *claims* the highest-priority runnable row (CAS `QUEUED→RUNNING`) → the task sends
`GET` with `Range: bytes=<offset>-` and `If-Range: <etag>` → streams to `.part` → checkpoints (`fsync`, then write offset to DB) →
verifies → atomically publishes (rename or MediaStore) → CAS `VERIFYING→COMPLETED` → emits the completion event (only the CAS winner emits).

**Observe:** a Room `Flow` of the row, combined with the in-memory progress `StateFlow` (`combine`), throttled, and mapped to public `DownloadInfo`.

> **Key principle:** the DB row is the durable *command* and *state*. The engine is a disposable cache of "what is running
> right now". Any process can die between any two lines, and the Reconciler plus idempotent steps make that safe.

### State machine
```
 enqueue ─► QUEUED ──claim──► RUNNING ──all bytes──► VERIFYING ──ok──► COMPLETED
             ▲ ▲ ▲              │  │  │                  │
             │ │ │  net lost    │  │  │                  └─ checksum mismatch ─► (restart once) ─► FAILED
             │ │ └── WAITING_NETWORK ◄┘  │
             │ └──── RETRY_SCHEDULED ◄───┘ (transient error, attempts left; timer → QUEUED)
             │                       │
             └─ resume ── PAUSED ◄───┘ (pause)            RUNNING ─fatal/attempts exhausted─► FAILED
 any non-terminal ─cancel─► CANCELLED                      FAILED ─retry()─► QUEUED
```
Every transition is a **conditional UPDATE** (`... WHERE id=? AND status IN (...)`), a compare-and-set in SQL.
That single rule removes most races (cancel vs. complete, pause vs. checkpoint, two drainers claiming the same row).

---

## D. Android-Specific Architecture

| Component | Used? | How and why |
|---|---|---|
| Activity / Fragment | Consumer only | Collect with `repeatOnLifecycle(STARTED)` or `collectAsStateWithLifecycle()`. The library never holds UI references |
| ViewModel / UI state | Consumer only | Map `DownloadInfo` → screen `UiState` (example below) |
| Repository / UseCase | Consumer | e.g. `DownloadLectureUseCase` resolves a URL, then enqueues |
| **Room** | Yes | Library-private DB file (`downloader.db`). The library owns its schema and migrations, separate from the host's DB |
| DataStore | Minor | Only small global markers (e.g. `lastReconciledAt`). Queues are relational, so they belong in Room |
| **OkHttp** | Yes | Derived from the host client with `newBuilder()`, which shares the connection pool and dispatcher. **`cache(null)`**, no body-logging interceptor |
| **Coroutines / Flow** | Yes | Engine scope = `SupervisorJob` + `Dispatchers.IO.limitedParallelism(n)`. Progress via `StateFlow` |
| **WorkManager** | Yes | Durability, constraints, reboot rescheduling, and long-running work via `setForeground` |
| **User-initiated data transfer (UIDT) jobs** | API 34+ | For *user-initiated* large downloads. Run through `JobScheduler` and are not subject to the `dataSync` FGS time limit |
| Foreground service | Indirect | Through WorkManager's `SystemForegroundService` with `foregroundServiceType="dataSync"` |
| BroadcastReceiver | Minimal | **Don't** listen for `CONNECTIVITY_ACTION` (manifest receivers stopped getting it for apps targeting N+). Notification actions use `PendingIntent`s. Reboot is handled by WorkManager's own receiver |
| NotificationManager | Optional module | Channel `downloads` at `IMPORTANCE_LOW`. Updates throttled to ≤1/s (the system rate-limits frequent updates and drops the excess) |

### Choosing the execution host (the most important Android decision here)
| Situation | Mechanism | Why |
|---|---|---|
| App in foreground, small file | In-process engine (still persisted) | Lowest latency. No scheduling overhead |
| User-initiated, large, API 34+ | **UIDT job** (`JobInfo.Builder.setUserInitiated(true)`) | Built for exactly this. Shows a notification, and no `dataSync` 6 h/24 h quota (Android 15) |
| User-initiated, large, API < 34 | WorkManager worker + `setForeground` (`dataSync`) | Survives backgrounding. Shows a user-visible notification |
| Silent prefetch | WorkManager with constraints (unmetered, battery not low, storage not low) | The system batches it for the battery |
| Waiting on network or a retry timer | No running process; WorkManager with constraints or an initial delay | Never keep a process alive just to wait |

### Manifest contributed by the library (merged into the app)
```xml
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
<uses-permission android:name="android.permission.RUN_USER_INITIATED_JOBS" />
<!-- POST_NOTIFICATIONS is requested by the *host app* at a sensible moment, never by the library -->

<application>
    <service
        android:name="androidx.work.impl.foreground.SystemForegroundService"
        android:foregroundServiceType="dataSync"
        tools:node="merge" />
    <service
        android:name="com.rahul.downloaderlib.work.DownloadJobService"
        android:permission="android.permission.BIND_JOB_SERVICE"
        android:exported="false" />

    <!-- Lets the host open completed AppFiles/AppCache downloads with ACTION_VIEW -->
    <provider
        android:name="com.rahul.downloaderlib.io.DownloaderFileProvider"
        android:authorities="${applicationId}.downloader.fileprovider"
        android:exported="false"
        android:grantUriPermissions="true">
        <meta-data
            android:name="android.support.FILE_PROVIDER_PATHS"
            android:resource="@xml/downloader_file_paths" />
    </provider>
</application>
```
Source: `downloaderlib/src/main/AndroidManifest.xml`. The sample app declares `POST_NOTIFICATIONS` itself and asks for it
when the user starts the first download (`DownloadsEffect.RequestNotificationPermission`).

### The drain worker
```kotlin
internal class DownloadDrainWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    // The worker can run in a fresh process (after a kill or reboot) before any UI exists,
    // so the engine is obtained from a process-wide registry, not from an Activity or a DI graph.
    private val engine = DownloaderRegistry.engine(appContext)

    override suspend fun doWork(): Result {
        if (engine.hasUserVisibleWork()) {
            try {
                setForeground(foregroundInfo())
            } catch (e: IllegalStateException) {
                // API 31+: FGS start from background can be refused (ForegroundServiceStartNotAllowedException
                // extends IllegalStateException). Continue as a normal worker; the ~10 min worker limit applies,
                // and WorkManager will reschedule us. Progress is checkpointed, so nothing is lost.
            }
        }
        return when (val outcome = engine.drain()) {      // suspends until queue empty or blocked
            DrainOutcome.Empty -> Result.success()
            is DrainOutcome.Blocked -> {                  // e.g. remaining items need Wi-Fi, or next retry is in 3 min
                engine.host.scheduleDrain(outcome.constraints, outcome.initialDelay)
                Result.success()
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo()

    private fun foregroundInfo(): ForegroundInfo {
        val notification = engine.notifications.summary(applicationContext, cancelId = id)
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }
}
```

```kotlin
internal class WorkManagerHost(private val workManager: WorkManager) : ExecutionHost {
    override fun scheduleDrain(constraints: Constraints, initialDelay: Duration) {
        val request = OneTimeWorkRequestBuilder<DownloadDrainWorker>()
            .setConstraints(constraints)
            .setInitialDelay(initialDelay.inWholeMilliseconds, TimeUnit.MILLISECONDS)
            .build()
        // APPEND_OR_REPLACE, not KEEP: with KEEP, an enqueue that races with a drainer that is just exiting
        // ("queue empty") would be silently dropped. That is the classic lost-wakeup bug. Appending guarantees one
        // more drain pass after the current one. That pass exits in milliseconds if nothing is left.
        workManager.enqueueUniqueWork(UNIQUE_DRAIN, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }
}
```

### User-initiated job on API 34+
```kotlin
@RequiresApi(34)
internal fun scheduleUserInitiated(context: Context, download: DownloadEntity) {
    val scheduler = context.getSystemService(JobScheduler::class.java)
    val network = NetworkRequest.Builder()
        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .apply { if (download.networkPolicy == NetworkPolicy.UNMETERED) addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) }
        .build()
    val job = JobInfo.Builder(JOB_ID /* stable constant, not a hash of the id */,
            ComponentName(context, DownloadJobService::class.java))
        .setUserInitiated(true)              // must be scheduled while the app is visible to the user
        .setRequiredNetwork(network)
        .setEstimatedNetworkBytes(download.totalBytes ?: JobInfo.NETWORK_BYTES_UNKNOWN, 0)
        .build()
    scheduler.schedule(job)
}
// DownloadJobService.onStartJob(): call setNotification(...) promptly, then run engine.runSingle(id) in a scope
// cancelled from onStopJob(); onStopJob returns true so the system reschedules.
```

### Consumer side: the sample app (MVI + manual DI)
The `:app` module shows the intended usage. It has **no Hilt**: `AppContainer` builds the graph by hand and gets the
`Downloader` from `DownloaderRegistry`, so the UI and a WorkManager worker in a fresh process share **one engine**.

```
DownloadsScreen ──Intent──► DownloadsViewModel ──Result──► DownloadsReducer ──State──► DownloadsScreen
                                   │   ▲                                         
                                   │   └── repository.observeDownloads()  (Room Flow via observeByTag)
                                   └──Effect (one-shot: snackbar, open file, ask POST_NOTIFICATIONS)──► Screen
```

```kotlin
// app/src/main/java/com/rahul/downloader/data/DownloadRepository.kt
class DefaultDownloadRepository(private val downloader: Downloader) : DownloadRepository {

    override fun observeDownloads(): Flow<List<DownloadInfo>> =
        downloader.observeByTag(TAG_USER_DOWNLOADS)

    override suspend fun startDownload(url: String, fileName: String, wifiOnly: Boolean): DownloadId =
        downloader.enqueue(
            DownloadRequest.Builder(url, Destination.AppFiles(relativePath = "downloads/$fileName"))
                .tag(TAG_USER_DOWNLOADS)
                .dedupeKey(url)
                .networkPolicy(if (wifiOnly) NetworkPolicy.UNMETERED else NetworkPolicy.ANY)
                .visibility(Visibility.USER_VISIBLE)
                .build()
        )
    // pause / resume / cancel / retry / delete delegate to the Downloader
}
```

```kotlin
// app/src/main/java/com/rahul/downloader/feature/downloads/DownloadsViewModel.kt
class DownloadsViewModel(
    private val repository: DownloadRepository,
    private val mapper: DownloadUiMapper = DownloadUiMapper(),
) : MviViewModel<DownloadsState, DownloadsIntent, DownloadsEffect>(DownloadsState()) {
    init {
        repository.observeDownloads()
            .map { list -> list.map(mapper::map) }      // DownloadInfo → DownloadItemUi
            .distinctUntilChanged()
            .onEach { reduce(DownloadsResult.ItemsLoaded(it)) }
            .launchIn(viewModelScope)
    }
    // Pause/Resume/Cancel/Retry/Delete call the repository and change no state by hand:
    // the library emits the new state through observeByTag.
}
```
The download survives configuration changes and process death because the state lives in Room, not in the ViewModel.
The ViewModel just re-subscribes.

---

## E. Internal Component Design

### Public API (explicit API mode; small, stable, Kotlin-first)
```kotlin
public interface Downloader {
    public suspend fun enqueue(request: DownloadRequest): DownloadId   // idempotent with dedupeKey
    public fun observe(id: DownloadId): Flow<DownloadInfo?>
    public fun observeByTag(tag: String): Flow<List<DownloadInfo>>
    public suspend fun get(id: DownloadId): DownloadInfo?
    public suspend fun pause(id: DownloadId)
    public suspend fun resume(id: DownloadId)
    public suspend fun cancel(id: DownloadId, deletePartial: Boolean = true)
    public suspend fun retry(id: DownloadId)
    public suspend fun delete(id: DownloadId, deleteFile: Boolean = true)   // remove record (+ file)
}

@JvmInline public value class DownloadId(public val value: String)

public class DownloadRequest private constructor(builder: Builder) {   // not a data class (binary compat)
    public val url: String = builder.url
    public val destination: Destination = builder.destination
    public val headers: Map<String, String> = builder.headers.toMap()
    public val priority: Priority = builder.priority
    public val networkPolicy: NetworkPolicy = builder.networkPolicy
    public val checksum: Checksum? = builder.checksum
    public val tag: String? = builder.tag
    public val dedupeKey: String? = builder.dedupeKey
    public val visibility: Visibility = builder.visibility             // USER_VISIBLE | BACKGROUND

    public class Builder(internal val url: String, internal val destination: Destination) {
        internal val headers = mutableMapOf<String, String>()
        internal var priority = Priority.NORMAL
        internal var networkPolicy = NetworkPolicy.ANY
        internal var checksum: Checksum? = null
        internal var tag: String? = null
        internal var dedupeKey: String? = null
        internal var visibility = Visibility.USER_VISIBLE
        public fun header(name: String, value: String): Builder = apply { headers[name] = value }
        public fun priority(p: Priority): Builder = apply { priority = p }
        public fun networkPolicy(p: NetworkPolicy): Builder = apply { networkPolicy = p }
        public fun checksum(c: Checksum): Builder = apply { checksum = c }
        public fun tag(t: String): Builder = apply { tag = t }
        public fun dedupeKey(k: String): Builder = apply { dedupeKey = k }
        public fun visibility(v: Visibility): Builder = apply { visibility = v }
        public fun build(): DownloadRequest = DownloadRequest(this)
    }
}

public sealed interface Destination {
    public class AppFiles(public val relativePath: String) : Destination          // filesDir/…, no permission
    public class AppCache(public val relativePath: String) : Destination          // evictable, quota-managed
    public class PublicDownloads(public val displayName: String, public val mimeType: String) : Destination // MediaStore (API 29+)
}

public sealed interface DownloadState {
    public object Queued : DownloadState
    public class WaitingForNetwork(public val policy: NetworkPolicy) : DownloadState
    public class Running(public val bytes: Long, public val total: Long?, public val bytesPerSecond: Long) : DownloadState
    public class Paused(public val bytes: Long, public val total: Long?, public val reason: PauseReason) : DownloadState
    public class RetryScheduled(public val attempt: Int, public val atEpochMs: Long, public val cause: DownloadError) : DownloadState
    public object Verifying : DownloadState
    public class Completed(public val uri: Uri, public val sizeBytes: Long) : DownloadState
    public class Failed(public val error: DownloadError) : DownloadState
    public object Cancelled : DownloadState
}
```
Why `enqueue` is `suspend`: it does a DB insert and must return a *durable* id. A Java-friendly `DownloaderCompat`
(returning `ListenableFuture`) ships in a separate artifact so the core stays free of Guava.

### Extension points (Strategy / Chain-of-Responsibility)
```kotlin
public interface HttpTransport { public suspend fun open(request: TransportRequest): TransportResponse }

public fun interface UrlResolver {             // refresh expiring signed URLs or tokens
    public suspend fun resolve(original: String, reason: ResolveReason): ResolvedUrl
}
public fun interface DownloadInterceptor {      // add headers, rewrite hosts, inject faults in tests
    public suspend fun intercept(chain: DownloadInterceptor.Chain): TransportResponse
    public interface Chain { public val request: TransportRequest; public suspend fun proceed(r: TransportRequest): TransportResponse }
}
public interface PostProcessor {                // unzip, decrypt, move into a content provider…
    public suspend fun process(file: File, info: DownloadInfo): File
}
public interface NotificationProvider { /* summary + per-item notifications */ }
public interface DownloadEventListener {        // like OkHttp's EventListener: metrics hooks, never throws
    public fun onEvent(event: DownloadEvent) {}
}
public interface RetryPolicy { public fun nextDelay(attempt: Int, serverHint: Duration?): Duration? }
```

### Configuration (Builder) and DI
The library **must not** force a DI framework on consumers. It uses constructor injection internally and exposes a builder:
```kotlin
val downloader = Downloader.Builder(appContext)
    .transport(OkHttpTransport(baseClient))       // shares host's pool + TLS config
    .urlResolver(SignedUrlResolver(assetApi))
    .maxConcurrent(3)
    .retryPolicy(ExponentialBackoff(base = 2.seconds, cap = 5.minutes, maxAttempts = 8))
    .eventListener(DownloadMetrics(analytics))
    .build()
```
For a Hilt consumer (the sample app uses manual DI in `AppContainer` instead):
```kotlin
@Module @InstallIn(SingletonComponent::class)
object DownloaderModule {
    @Provides @Singleton
    fun downloader(@ApplicationContext ctx: Context, client: OkHttpClient, api: AssetApi): Downloader =
        DownloaderRegistry.getOrInit(ctx) { Downloader.Builder(ctx).transport(OkHttpTransport(client)).urlResolver(SignedUrlResolver(api)).build() }
}
```
**Process-death subtlety:** WorkManager may instantiate `DownloadDrainWorker` in a new process *before* any Hilt-injected
class has run. So the host's `Application` implements `Downloader.ConfigProvider` (the same pattern as WorkManager's
`Configuration.Provider`), and `DownloaderRegistry` builds the engine lazily from it. Without this, a reboot-triggered
worker has no URL resolver and fails every signed URL.

### Internal classes
`DownloaderImpl`, `DownloadEngine`, `DownloadTask`, `SegmentPlanner`, `ProgressTracker`, `Reconciler`, `NetworkMonitor`,
`StateMachine` (owns the legal transitions), `DownloadDao`, `FileSink`, `IntegrityVerifier`, `ExponentialBackoff`,
`WorkManagerHost`, `DownloadJobService`.

### Patterns used and why
| Pattern | Where | Why |
|---|---|---|
| Facade | `Downloader` | Hides the engine. The API stays small |
| Builder | Config, `DownloadRequest` | Many optional params, Java-friendly, binary-safe evolution |
| Strategy | `HttpTransport`, `RetryPolicy`, `UrlResolver` | Swappable behavior without forking |
| Chain of Responsibility | `DownloadInterceptor` | Cross-cutting concerns (auth, headers, fault injection) |
| State machine + CAS | `StateMachine`, DAO | Race-free transitions |
| Command (durable) | DB row | Intent outlives the process |
| Observer | `Flow` | Lifecycle-aware observation without listener leaks |

### Modularization
**Today** the project has two modules. The library is split by **package** so it can later become separate modules:
```
:app             sample Compose app (MVI)                        com.rahul.downloader
:downloaderlib   public API + engine + Room + OkHttp + WorkManager com.rahul.downloaderlib
                 ├─ (root)        public API: interfaces + models
                 ├─ core/         engine, task, state machine, reconciler
                 ├─ store/        Room DB, DAO, entity
                 ├─ network/      OkHttpTransport, NetworkMonitor
                 ├─ io/           FileSink, IntegrityVerifier, FilePublisher
                 ├─ work/         ExecutionHost, drain worker, UIDT JobService
                 └─ notification/ default NotificationProvider
```
**Target split** once other teams consume it:
```
:downloader-api            pure Kotlin interfaces + models (features depend only on this; trivial to fake)
:downloader-core           engine, Room store, reconciler
:downloader-okhttp         HttpTransport implementation
:downloader-workmanager    ExecutionHost + DownloadJobService (UIDT)
:downloader-notifications  default NotificationProvider
:downloader-testing        FakeDownloader, RangeMockServer helpers
:downloader-bom            aligns versions
```

### The core task (resume logic)
```kotlin
internal class DownloadTask(
    private val entity: DownloadEntity,
    private val transport: HttpTransport,
    private val store: DownloadStore,
    private val fileSink: FileSink,
    private val progress: ProgressTracker,
) {
    suspend fun run(): TaskOutcome {
        val temp = fileSink.tempFile(entity.id)                 // noBackupFilesDir/downloader/<id>.part
        var offset = fileSink.truncateTo(temp, minOf(entity.downloadedBytes, temp.length()))  // see §F invariant

        val response = transport.open(
            TransportRequest(
                url = entity.resolvedUrl ?: entity.url,
                headers = entity.headers + mapOf("Accept-Encoding" to "identity") + rangeHeaders(offset, entity),
            )
        )
        response.use {
            when (response.code) {
                206 -> if (response.contentRangeStart() != offset) return TaskOutcome.Restart("Content-Range mismatch")
                200 -> {                                         // server ignored Range, or If-Range validator changed
                    if (offset > 0) offset = fileSink.truncateTo(temp, 0)
                    store.saveValidators(entity.id, response.strongEtag(), response.lastModified(), response.contentLength)
                }
                416 -> return if (offset == entity.totalBytes) TaskOutcome.BytesComplete else TaskOutcome.Restart("416")
                401, 403 -> return TaskOutcome.CredentialsExpired      // → UrlResolver once, then fatal
                404, 410 -> return TaskOutcome.Fatal(DownloadError.NotFound(response.code))
                408, 429, in 500..599 -> return TaskOutcome.Transient(response.code, response.retryAfter())
                else -> return TaskOutcome.Fatal(DownloadError.Http(response.code))
            }
            fileSink.ensureSpace(temp, remaining = response.contentLength)   // StatFs + StorageManager.allocateBytes

            fileSink.openForAppend(temp).use { out ->
                val buffer = ByteArray(BUFFER_SIZE)              // 64 KiB
                val body = response.body
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = body.read(buffer)
                    if (read == -1) break
                    out.write(buffer, 0, read)
                    offset += read
                    progress.onBytes(entity.id, offset)          // in-memory, cheap
                    if (progress.shouldCheckpoint(entity.id, offset)) {
                        out.sync()                               // fsync FIRST…
                        store.checkpoint(entity.id, offset)      // …THEN record the offset
                    }
                }
                out.sync()
                store.checkpoint(entity.id, offset)
            }
        }
        return TaskOutcome.BytesComplete
    }

    private fun rangeHeaders(offset: Long, e: DownloadEntity): Map<String, String> =
        if (offset == 0L) emptyMap() else buildMap {
            put("Range", "bytes=$offset-")
            // If-Range requires a STRONG validator. A weak ETag (W/"…") must not be sent.
            (e.strongEtag ?: e.lastModified)?.let { put("If-Range", it) }
        }
}
```
Why `Accept-Encoding: identity`: OkHttp adds transparent gzip only when there is **no** `Range` header. So the *first*
(offset 0) request could negotiate gzip. You then get no `Content-Length` (no total for progress) and often a **weak** or
variant-specific `ETag`, so the later `If-Range` resume fails. Forcing identity keeps every request on the same representation.

---

## F. Data and Storage Design

### Schema (Room)
Defined by `store/DownloadEntity.kt`, exported to `downloaderlib/schemas/` (version 1). The DB file is `downloader.db`.
```sql
CREATE TABLE downloads (
  id                TEXT PRIMARY KEY,           -- UUID generated client-side
  dedupe_key        TEXT,                       -- UNIQUE index; NULL allowed (SQLite permits multiple NULLs)
  url               TEXT NOT NULL,
  resolved_url      TEXT,                       -- refreshed signed URL
  headers           TEXT NOT NULL,              -- JSON (Converters)
  dest_type         INTEGER NOT NULL,           -- APP_FILES / APP_CACHE / PUBLIC_DOWNLOADS
  dest_path         TEXT NOT NULL,
  mime_type         TEXT,
  final_uri         TEXT,                       -- published file / MediaStore item
  status            INTEGER NOT NULL,
  pause_reason      INTEGER,
  total_bytes       INTEGER,                    -- NULL if unknown (chunked)
  downloaded_bytes  INTEGER NOT NULL,           -- durable checkpoint (≤ fsynced bytes)
  strong_etag       TEXT,
  last_modified     TEXT,
  checksum_algo     TEXT,
  checksum_value    TEXT,
  priority          INTEGER NOT NULL,
  network_policy    INTEGER NOT NULL,           -- 0 ANY, 1 NOT_ROAMING, 2 UNMETERED
  visibility        INTEGER NOT NULL,
  attempt           INTEGER NOT NULL,
  next_retry_at     INTEGER,
  restart_count     INTEGER NOT NULL,           -- bytes thrown away; key quality metric
  integrity_retries INTEGER NOT NULL,           -- checksum-mismatch restarts (max 1)
  error_code        INTEGER,
  http_code         INTEGER,
  error_message     TEXT,
  tag               TEXT,
  created_at        INTEGER NOT NULL,
  updated_at        INTEGER NOT NULL
);
CREATE UNIQUE INDEX index_downloads_dedupe_key ON downloads(dedupe_key);
CREATE INDEX index_downloads_status_priority_created_at ON downloads(status, priority, created_at);
CREATE INDEX index_downloads_tag ON downloads(tag);
```
A `segments` table (per-segment progress for multi-connection downloads) is planned. `SegmentPlanner` already exists, and
the default is one segment (see §H).

### Atomic claim (CAS) in the DAO
```kotlin
// downloaderlib/src/main/java/com/rahul/downloaderlib/store/DownloadDao.kt
@Dao
internal abstract class DownloadDao {
    @Query(
        "SELECT * FROM downloads WHERE status IN (${Status.QUEUED}, ${Status.WAITING_NETWORK}, ${Status.RETRY_SCHEDULED}) " +
            "AND (next_retry_at IS NULL OR next_retry_at <= :now) AND network_policy <= :maxPolicy " +
            "ORDER BY priority DESC, created_at ASC LIMIT 1"
    )
    abstract suspend fun nextRunnable(now: Long, maxPolicy: Int): DownloadEntity?

    @Query("UPDATE downloads SET status = :to, updated_at = :now WHERE id = :id AND status IN (:from)")
    abstract suspend fun cas(id: String, from: List<Int>, to: Int, now: Long): Int

    /** Atomic claim: SELECT best candidate, then CAS it to RUNNING. Two drainers can never claim one row. */
    @Transaction
    open suspend fun claimNext(now: Long, maxPolicy: Int): DownloadEntity? {
        val candidate = nextRunnable(now, maxPolicy) ?: return null
        return if (cas(candidate.id, StateMachine.RUNNABLE, Status.RUNNING, now) == 1) {
            candidate.copy(status = Status.RUNNING, updatedAt = now)
        } else null
    }

    /** Progress is written without touching status (pause/cancel may have changed it). */
    @Query("UPDATE downloads SET downloaded_bytes = :bytes, updated_at = :now WHERE id = :id AND status != ${Status.CANCELLED}")
    abstract suspend fun checkpoint(id: String, bytes: Long, now: Long): Int
}
```
`maxPolicy` is 2 on an unmetered network (everything can run) and 0 on a metered one (only `ANY`).

### Files and the durability invariant
```
noBackupFilesDir/downloader/<id>.part   in-flight bytes (excluded from Auto Backup, never visible to users)
filesDir/<relativePath>                 final, via atomic rename (same filesystem)
cacheDir/<relativePath>                 final for AppCache destinations (quota + LRU, OS may also clear it)
MediaStore.Downloads (IS_PENDING=1→0)   final for PublicDownloads (API 29+)
```
- **Invariant:** `db.downloaded_bytes ≤ bytes durably on disk`. Always `fsync`, *then* write the checkpoint.
- **On resume:** `offset = min(db.downloaded_bytes, file.length())`, then **truncate** the file to `offset`. Bytes after the
  checkpoint may never have been synced (power loss), so you can't trust them. The final checksum is the last line of defense.
- **Why `noBackupFilesDir`:** a multi-GB `.part` in `filesDir` could be swept into Auto Backup, and `cacheDir` can be wiped by the
  OS mid-download. Exclude `downloader.db` from backup too, because restored rows would point to files that don't exist.
- **Atomic publish:** `rename(.part → final)` is atomic on the same filesystem, so a reader never sees a half-written final file.
  For MediaStore: insert with `IS_PENDING=1`, copy (or write directly into the pending item and persist `media_uri`), then set `IS_PENDING=0`.

### Caching strategy
| Layer | Policy |
|---|---|
| **Completed-file cache** | `enqueue()` with a `dedupeKey` that already has a `COMPLETED` row and an existing file returns the existing id with no network call. Optional revalidation via conditional `HEAD`/`GET` with `If-None-Match` for "latest" assets |
| **HTTP cache** | **Disabled** for download bodies (`cache(null)`). OkHttp's cache would store a second copy of a 2 GB file |
| **AppCache quota** | `maxCacheBytes`. LRU eviction of completed `AppCache` items by `last_accessed`. The Reconciler marks rows whose file the OS removed |
| **In-memory** | Only live progress (`StateFlow` per active id). No second metadata cache, because Room Flow already invalidates |

### Cache invalidation
Prefer **immutable, versioned URLs** (`/assets/model-v42.tflite`), so invalidation becomes a new key. For mutable URLs:
`If-Range` makes the server send `200` when the object changed, and the task restarts from zero. That prevents
**splicing an old prefix onto a new suffix**, a corruption a naive `Range: bytes=N-` resume would silently produce.

### Sync and conflicts
These are mostly N/A. The "conflicts" are duplicate enqueues (solved by the `UNIQUE(dedupe_key)` index plus insert-or-ignore,
then select) and multiple processes (the engine runs in a **single designated process**; other processes only read via Room
with `enableMultiInstanceInvalidation()`).

### Disk space
Before starting: `StatFs.availableBytes ≥ remaining × 1.05 + reserve`. On API 26+, prefer
`StorageManager.getAllocatableBytes()` and `allocateBytes(fd, bytes)`, which can make the system clear *other* apps' caches
to make room and preallocates the file to avoid fragmentation. On `ENOSPC` mid-write: `PAUSED(INSUFFICIENT_STORAGE)`,
then re-schedule with `setRequiresStorageNotLow(true)`.

---

## G. Concurrency and Threading

| Concern | Decision |
|---|---|
| Main thread | Only API calls that return immediately or suspend. All I/O happens on `IO` |
| Dispatchers | `Dispatchers.IO.limitedParallelism(maxConcurrent * 2)` for network/disk. Hashing on `Default` |
| Scopes | Library app scope `SupervisorJob() + io + CoroutineExceptionHandler(report)`. `drain()` runs inside the worker's scope, so WorkManager stopping the worker cancels all tasks |
| Concurrency limit | `Semaphore(maxConcurrent)` acquired **before** claiming a row, so you never claim work you can't run |
| Shared state | Room CAS for status. `ConcurrentHashMap<DownloadId, Job>` for running jobs. `MutableStateFlow.update {}` for progress |

### The drain loop
```kotlin
internal class DownloadEngine(/* store, taskFactory, network, clock, retryPolicy, config */) {
    private val permits = Semaphore(config.maxConcurrent)
    private val running = ConcurrentHashMap<DownloadId, Job>()
    private val wakeups = Channel<Unit>(Channel.CONFLATED)      // new enqueue, task finished, network change

    fun wake() { wakeups.trySend(Unit) }

    suspend fun drain(): DrainOutcome = withContext(io) { coroutineScope { drainLoop(this) } }

    private suspend fun drainLoop(scope: CoroutineScope): DrainOutcome {
        while (true) {
            permits.acquire()
            val next = store.claimNext(clock.now(), network.current().maxPolicyAllowed())
            if (next == null) {
                permits.release()
                if (running.isEmpty()) return store.blockedOutcome(clock.now())   // Empty or Blocked(constraints, delay)
                withTimeoutOrNull(store.millisUntilNextRetry(clock.now())) { wakeups.receive() }
                continue
            }
            val job = scope.launch(start = CoroutineStart.LAZY) { execute(next) }
            running[DownloadId(next.id)] = job
            job.invokeOnCompletion { running.remove(DownloadId(next.id)); permits.release(); wake() }
            job.start()
        }
    }
}
```

### Races and how each is resolved
| Race | Resolution |
|---|---|
| Cancel arrives while the task is publishing | Both sides CAS. Publish does `VERIFYING→COMPLETED`, cancel does `{non-terminal}→CANCELLED`. The loser cleans up (the publisher deletes the file if its CAS failed) |
| Pause during a write | Write `PAUSED` to the DB **first**, then cancel the job. The task's `finally` (under `NonCancellable`) writes its last checkpoint *without* touching status |
| Double tap → two enqueues | `UNIQUE(dedupe_key)`. The second insert is ignored and returns the same id |
| In-process engine and a worker in the same process both draining | One engine per process (registry). `claimNext` is CAS, so a row can't be claimed twice |
| Network flaps (Wi-Fi ↔ LTE in 200 ms) | `NetworkMonitor` debounces ~1–2 s before policy decisions |
| Completion event emitted twice after a crash mid-publish | Only the CAS winner of `→COMPLETED` emits. A retry after a crash sees `COMPLETED` and exits |

### Cancellation: the blocking-socket trap
Coroutine cancellation is cooperative, but `body.read()` is a **blocking** socket read, so `ensureActive()` isn't reached
until bytes arrive (up to `readTimeout`). Bridge cancellation to `Call.cancel()`, which closes the socket and makes the
blocked read throw immediately:
```kotlin
internal suspend fun <T> Call.executeCancellable(block: (Response) -> T): T = coroutineScope {
    val call = this@executeCancellable
    val canceller = launch { try { awaitCancellation() } finally { call.cancel() } }
    try {
        withContext(Dispatchers.IO) { call.execute().use(block) }
    } finally {
        canceller.cancel()      // normal completion: cancelling an already-finished call is a no-op
    }
}
```

---

## H. Network and Backend Communication

### Optional metadata endpoint (resolve and verify)
```
GET /v1/assets/lecture-42/download
200 OK
{
  "url": "https://cdn.example.com/v/lecture-42.mp4?Expires=1765012345&Signature=…",
  "expiresAt": "2026-12-06T10:15:00Z",
  "sizeBytes": 734003200,
  "sha256": "9f86d081884c7d65…",
  "etag": "\"a1b2c3\""
}
```
The SHA-256 comes from **your** backend, not the CDN, so a stale or poisoned edge can't vouch for itself.

### Resume exchange
```
GET /v/lecture-42.mp4 HTTP/1.1
Range: bytes=104857600-
If-Range: "a1b2c3"
Accept-Encoding: identity

HTTP/1.1 206 Partial Content
Content-Range: bytes 104857600-734003199/734003200
Content-Length: 629145600
ETag: "a1b2c3"
Accept-Ranges: bytes
```
If the object changed, the server responds `200 OK` with the full body. The client truncates to 0 and continues from that same response.

### Segmented (multi-connection) downloads: opt-in
For files over ~50 MB, when `Accept-Ranges: bytes` is present and HTTP/1.1 is in use: split into N (2–4) segments.
Each writes with `FileChannel.write(buffer, position)` (positional writes on a shared channel are safe), and the `segments`
table tracks per-segment progress. **Default N=1**, for these reasons:
- Over **HTTP/2**, all segments multiplex onto one TCP connection and share one congestion window, so there is little gain.
- It multiplies server and CDN load and can trip per-client rate limits.
- Real gains come from servers or CDNs that throttle per connection. Measure before you enable it.

### Timeouts
| Timeout | Value | Why |
|---|---|---|
| connect | 15 s | Mobile handshakes can be slow |
| read | 30 s | Detects stalled streams |
| **callTimeout** | **0 (none)** | It covers the *entire* call including the body, so any value would kill large downloads |

### Error classification → action
| Condition | Class | Action |
|---|---|---|
| `IOException` and `NetworkMonitor` says offline | Connectivity | `WAITING_NETWORK`. **Doesn't count as an attempt** |
| `SocketTimeoutException`, connection reset, online | Transient | Retry immediately once (new route), then backoff |
| 408 / 429 / 5xx | Transient | Exponential backoff with full jitter. Honor `Retry-After` |
| 401 / 403 | Credentials | `UrlResolver.resolve(EXPIRED)` once. Keep the offset only if the ETag/size is unchanged. Otherwise fatal |
| 404 / 410 | Fatal | `FAILED(NotFound)` |
| 416 | Range | Already complete? → verify. Otherwise restart |
| `SSLPeerUnverifiedException` / pinning failure | **Security fatal** | Never retry blindly. Report it |
| `ENOSPC` | Storage | `PAUSED(INSUFFICIENT_STORAGE)` + storage-not-low constraint |
| Checksum mismatch | Integrity | Restart from 0 **once** (could be an edge glitch), then `FAILED(Corrupt)` |

```kotlin
public class ExponentialBackoff(
    private val base: Duration = 2.seconds,
    private val cap: Duration = 5.minutes,
    private val maxAttempts: Int = 8,
    private val random: Random = Random.Default,
) : RetryPolicy {
    override fun nextDelay(attempt: Int, serverHint: Duration?): Duration? {
        if (attempt >= maxAttempts) return null
        serverHint?.let { return it.coerceAtMost(cap * 2) }
        val ceiling = (base.inWholeMilliseconds shl attempt.coerceAtMost(20)).coerceAtMost(cap.inWholeMilliseconds)
        return random.nextLong(0, ceiling + 1).milliseconds        // "full jitter" avoids thundering herds
    }
}
```

### Idempotency
`GET` is naturally idempotent. The library's *own* idempotency is (1) `enqueue` dedupe through a unique key, and (2) completion
side effects (callback, notification, analytics) that fire **only from the CAS winner**. That gives at-least-once transfer
with exactly-once completion.

### Offline behavior
`enqueue()` works offline: the row is inserted, the state is `WAITING_NETWORK`, and a drain is scheduled with `NetworkType.CONNECTED`
(or `UNMETERED`). Nothing polls. The OS wakes you.

---

## I. Failure Scenarios

| Scenario | What happens |
|---|---|
| **No internet at enqueue** | Row `WAITING_NETWORK`. WorkManager constraint wakes the drain when connected |
| **Network drops mid-download** | Read throws `IOException`. Last checkpoint is durable. → `WAITING_NETWORK` (no attempt consumed). On reconnect: `Range` from the checkpoint |
| **Wi-Fi → cellular with `UNMETERED` policy** | `NetworkMonitor` sees `NOT_METERED` drop → engine cancels the task, which checkpoints → `WAITING_NETWORK` with an unmetered constraint |
| **Wi-Fi → cellular with `ANY` policy** | The socket bound to Wi-Fi dies → immediate retry. OkHttp routes over the new default network |
| **API returns 5xx** | `RETRY_SCHEDULED` with jittered backoff. After max attempts, `FAILED(retryable=true)` so the UI can offer "Retry" |
| **App swiped from Recents** | With an FGS or UIDT job running, the download continues. Without one, the process may die and the job is rescheduled by the system |
| **Process killed (LMK)** | Row stuck in `RUNNING`. On next engine init, the **Reconciler** treats any `RUNNING` row as orphaned (single-process engine) → `QUEUED`, offset = min(checkpoint, file length), truncate |
| **Device reboot** | WorkManager reschedules pending work on boot. The Reconciler runs on first init |
| **Force-stop** | The OS cancels all jobs and alarms, and **nothing runs until the user opens the app again**. On next launch the Reconciler re-queues. Document this. It cannot be worked around |
| **User navigates away** | Nothing changes. Downloads are independent of UI. Flow collection stops via `repeatOnLifecycle` |
| **Same file requested twice at once** | Dedupe key → one row. Both callers observe the same id |
| **Backend/CDN returns an outdated object** | `If-Range` prevents splicing. SHA-256 from the backend metadata catches a stale full object → restart once, then `FAILED(Corrupt)` plus a metric |
| **Partial success: bytes done, publish failed** | Status `VERIFYING` is durable. Publish is idempotent: if the final file exists with the correct size/hash → complete. Otherwise publish again from `.part` |
| **Signed URL expired after 6 h paused** | 403 → `UrlResolver` → new URL, same ETag → resume from the offset |
| **Disk full** | `PAUSED(INSUFFICIENT_STORAGE)`. Resumes under a storage-not-low constraint. UI shows an actionable message |
| **Android 15 `dataSync` FGS time limit reached** | System calls `Service.onTimeout`, and the worker is stopped (check `getStopReason()`). The task checkpoints and the rest is rescheduled. Prefer UIDT for big user-initiated transfers |
| **Doze** | Deferred until a maintenance window, unless it's running as a user-visible FGS/UIDT |
| **`POST_NOTIFICATIONS` denied (13+)** | Work still runs. The FGS notification just doesn't appear in the shade (it shows in Task Manager) |
| **Server ignores `Range` (always 200)** | Every resume restarts from 0. Track `restart_count`. Optionally refuse very large non-resumable downloads on metered networks |
| **User clears app storage** | DB and files are gone together, so you start clean. "Clear cache" can't hurt in-flight data because `.part` isn't in `cacheDir` |

---

## J. Performance and Optimization

| Area | Technique |
|---|---|
| **Memory** | 64 KiB buffer per task (Okio already pools segments). No `HttpLoggingInterceptor` at `BODY` level, which would buffer the whole body. Flow emissions per *time slice*, not per read |
| **CPU** | Incremental SHA-256 while writing (`MessageDigest.update` per chunk). After a process-death resume, either re-hash the existing prefix once (costs I/O) or hash at the end on `Default`. Choose by file size |
| **DB** | Checkpoint every `max(4 MB, 2 s)`: a 2 GB file is about 500 writes. Room uses WAL. One transaction per state change |
| **UI** | `StateFlow` conflates. Throttle emissions to 250 ms, and the consumer applies `distinctUntilChanged()` on the integer percent |
| **Notifications** | Update at most ~1/s with `setOnlyAlertOnce(true)`. One **summary** notification for N downloads |
| **Battery** | One drain pass processes many queued items (one radio wake-up instead of N). Prefetch only when unmetered and charging. No exact alarms or manual wakelocks |
| **Network** | Connection reuse (shared pool). Dedupe. Conditional revalidation instead of re-download. Segmented only when measured to help |
| **Startup** | No work in `Application.onCreate` beyond lazy registration. Room opens on first use. The Reconciler runs on `IO` after the first frame |
| **Large data** | `Long` everywhere. `Content-Length` of `-1` → indeterminate progress. Preallocate with `allocateBytes` |
| **Throughput** | Large sequential writes. Avoid `flush()` per chunk. `fsync` only at checkpoints, because each one costs milliseconds on flash |

---

## K. Trade-offs

| Decision | Option A | Option B | Choice and rationale |
|---|---|---|---|
| Build vs. platform | **System `DownloadManager`**: zero code, survives app death, system notification | **Custom library** | Use `DownloadManager` for simple public-file downloads. Build custom when you need auth refresh, custom storage/encryption, checksums, priority, rich progress, or consistent behavior across OEMs |
| Execution | Own foreground service | WorkManager (+ UIDT on 34+) | **WorkManager + UIDT**: handles constraints, reboot, and quotas. An own FGS means reimplementing scheduling and fighting FGS start restrictions |
| Work granularity | One `WorkRequest` per download | **Single unique "drain" worker** | A drainer gives one notification and one FGS, global concurrency and priority, and fewer WorkManager rows. Per-download requests are simpler for 1–5 items |
| State storage | Sidecar `.meta` file per download | **Room** | Room enables queries (by tag, status), CAS transitions, and migrations. A sidecar avoids the DB dependency but makes listing and atomicity hard |
| Write location | Directly into the final destination | **`.part` + atomic publish** | Readers never see partial files. Costs one rename (free on the same filesystem) or one copy for MediaStore |
| Connections | Single | Segmented | Single by default. Segmented is opt-in, gated by data (HTTP/1.1, per-connection-throttled CDNs) |
| Progress persistence | Every chunk | **Time/byte-bounded checkpoints** | Bounded loss (≤4 MB) vs. thousands of writes |
| Public API types | Expose OkHttp `Request`/`Response` | **Own `TransportRequest`** | Decouples the library's major versions from OkHttp's (OkHttp 4 → 5) |

---

## L. Design Q&A
Follow-up questions on the design, with answers.

1. **"How do you guarantee the completion callback fires exactly once, even across process death?"**
   Completion is a CAS `VERIFYING→COMPLETED` in Room. Only the caller whose update affected one row emits side effects.
   If the process dies after the CAS but before the callback runs, the *durable* signal is the DB state. Consumers
   observe a `Flow` rather than a one-shot callback, so they still see `Completed` when they re-subscribe. If an external side
   effect is needed (analytics), record `completion_event_sent` in the same transaction as an outbox row.

2. **"A user queues 10,000 files (whole offline course catalog). What breaks?"**
   Per-download WorkRequests would bloat WorkManager's DB and scheduling, so use the drainer. `observeByTag` on 10k rows needs
   aggregation queries (`SUM(downloaded_bytes)`, `COUNT(*) GROUP BY status`) instead of emitting 10k objects. Pagination
   for any list UI. Batch inserts in one transaction. Prioritize visible items. A storage pre-check for the whole batch.

3. **"4 GB file, 3 GB free?"**
   Fail fast before transferring: `getAllocatableBytes()` accounts for cache the system can clear. If that's still short,
   return `PAUSED(INSUFFICIENT_STORAGE)` with the required bytes so the UI can deep-link to storage settings
   (`ACTION_MANAGE_STORAGE`). Never discover the problem at 75%.

4. **"How do you compute a stable ETA?"**
   Exponentially weighted moving average of throughput over ~5 s windows, ignoring the first second (TCP slow start).
   Show ETA only after it stabilizes. Round it (e.g. "about 3 min"). Reset on network change.

5. **"Pause from the notification while the app's UI is dead?"**
   The notification action is a `PendingIntent` to a non-exported receiver, which calls `goAsync()` →
   writes `PAUSED` → cancels the task in the same process (the worker's process is alive since it's running). For a whole-queue stop,
   use `WorkManager.createCancelPendingIntent(workId)`.

6. **"User logs out mid-download."**
   Downloads carry an `owner_account` column. On logout: cancel and delete that owner's rows and files (privacy). The
   `UrlResolver` must not refresh credentials for a logged-out account. A tag-based `cancelByTag("account:123")` API.

7. **"The CDN intermittently answers 200 to range requests."**
   The task handles it (truncate and continue from the same response), but it wastes bytes. Track `restart_count` and
   bytes discarded per host. If a host is consistently non-resumable, mark it so large files on metered networks need
   confirmation. Escalate to the CDN team with data.

8. **"Content must be encrypted at rest."**
   Wrap `FileSink` in a streaming AEAD (Tink `StreamingAead`, keyed from Android Keystore). Resume requires a *segment-based*
   streaming cipher, because you can't append to a single GCM stream. Note: `androidx.security:security-crypto` is deprecated, so use Tink
   directly. Checksum verification then happens on plaintext during the write.

9. **"Migrate from the old `DownloadManager`-based code without losing in-flight downloads."**
   A one-time migrator: query `DownloadManager` for running/paused ids → for each, enqueue in the new library with the same
   destination and offset = bytes already written (if the file is accessible and the server supports ranges) → remove from
   `DownloadManager`. Gate it behind a feature flag. Make the migration idempotent with a DataStore flag.

10. **"How do you know it works in production?"**
    `DownloadEventListener` → metrics: completion rate per size bucket, p50/p95 time-to-complete, bytes downloaded vs.
    bytes kept (waste ratio), resume success rate, checksum-failure rate, failure reasons, FGS-timeout stops, by OS version
    and OEM. Set SLOs (e.g. ≥99% of started user-initiated downloads complete within 24 h) and alert on regressions after releases.

11. **"How would you test resume correctness?"**
    MockWebServer with a range-aware dispatcher plus random disconnects (see Testing), then a property test: for N random
    interruption points, the final SHA-256 equals the source's. Instrumented chaos: `am kill` mid-download, airplane-mode
    toggles, reboot an emulator.

12. **"What changes for HLS/DASH video offline?"**
    It's no longer one file. It's a manifest plus thousands of segments, track selection, and DRM licenses. Use Media3's
    `DownloadService`/`DownloadManager`, which already handles segment-level resume and the cache layout the player
    reads. Your library can share the execution host and notifications.

13. **"Why not just use `Dispatchers.IO` and a `Service`?"**
    A plain service started from the background is blocked (API 26+ background-start limits, API 31+ FGS-start limits), gets killed,
    and doesn't survive reboot. You'd end up rebuilding WorkManager, and doing it worse.

---

## M. Senior vs. Staff vs. Principal Expectations

| Dimension | Senior (4–7 yrs) | Staff (7–12 yrs) | Principal (12–15+ yrs) |
|---|---|---|---|
| Scope | A correct, resumable library with a clean API | A **platform component** used by many teams with an SLO | A **transfer platform strategy** across download, upload, and media for the org |
| Core design | Range/If-Range resume, Room SSOT, WorkManager, Flow, retries with jitter | CAS state machine, fsync invariant, lost-wakeup fix, process-death reconciliation, UIDT vs. FGS by API level | Shared engine for upload and download, unified execution host, and the policy layer shared with iOS (state machine only, since iOS `URLSession` background sessions differ) |
| Platform rules | Knows FGS needs a notification | Maps Android 12/13/14/15 changes (FGS start limits, POST_NOTIFICATIONS, FGS types, UIDT, `dataSync` limits) to concrete code paths | Tracks upcoming platform changes and sets a policy for adopting them across all apps |
| API design | Builder, Flow, sealed state | Explicit API mode, binary-compat validation, deprecation policy, `-api` module for fakes | SDK governance: semver contract, support windows, a BOM across many SDKs |
| Reliability | Handles failures listed in the prompt | Defines metrics, SLOs, dashboards, alerts. Uses chaos tests in CI | Co-designs with backend and CDN: checksums in manifests, signed-URL TTLs, delta updates, egress cost budgets |
| Trade-offs | Single vs. segmented | Build vs. `DownloadManager` vs. Media3, backed by data | Build vs. buy across the org, total cost of ownership, data-cost policy for emerging markets |

---

## N. Testing Strategy

| Layer | Tooling | What to cover |
|---|---|---|
| Pure logic | JUnit + kotlinx-coroutines-test (`runTest`, virtual time) | `RetryPolicy` jitter bounds, error classification table, state-machine legal/illegal transitions (table-driven), segment planning |
| Engine + task | **MockWebServer** + in-memory Room (Robolectric) + fake `Clock` | 206 resume, 200-on-range, ETag change, 416, 503 with `Retry-After`, disconnect mid-body, slow body + cancel, auth refresh |
| Room | `MigrationTestHelper` with exported schemas | Every schema version migrates with in-flight rows intact |
| WorkManager | `work-testing`: `WorkManagerTestInitHelper`, `TestDriver.setAllConstraintsMet`, `TestListenableWorkerBuilder` | Constraint gating, reschedule on `Blocked`, `APPEND_OR_REPLACE` behavior |
| Property-based | Random interruption offsets | Final SHA-256 always equals the source's |
| Instrumented chaos | `adb shell am kill`, airplane mode toggle, reboot emulator, fill disk | End-to-end recovery |
| Consumer support | `:downloader-testing` → `FakeDownloader` with scriptable states | Teams test their UI without a network |
| App (MVI) | JUnit, fake `DownloadRepository` | Pure reducer transitions, input validation |

**Tests in this repo today**
| Test | Covers |
|---|---|
| `downloaderlib/.../ExponentialBackoffTest.kt` | Jitter bounds, cap, max attempts, `Retry-After` hint |
| `downloaderlib/.../core/StateMachineTest.kt` | Legal and illegal transitions |
| `downloaderlib/.../core/ErrorCodesTest.kt` | Error classification table |
| `downloaderlib/.../core/ProgressTrackerTest.kt` | Checkpoint cadence (4 MB / 2 s), throttled emission |
| `downloaderlib/.../core/SegmentPlannerTest.kt` | Segment splitting and edge cases |
| `downloaderlib/.../network/HttpHeadersTest.kt` | `Content-Range`, strong vs. weak `ETag`, `Retry-After` parsing |
| `app/.../feature/downloads/DownloadsReducerTest.kt` | MVI reducer |
| `app/.../feature/downloads/DownloadInputValidatorTest.kt` | URL / file-name validation |

Run them with `./gradlew test`.

Range-aware MockWebServer dispatcher:
```kotlin
class RangeDispatcher(private val bytes: ByteArray, private val etag: String = "\"v1\"") : Dispatcher() {
    override fun dispatch(request: RecordedRequest): MockResponse {
        val start = request.getHeader("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toLongOrNull()
        val ifRange = request.getHeader("If-Range")
        if (start == null || (ifRange != null && ifRange != etag)) {
            return MockResponse().setHeader("ETag", etag).setBody(Buffer().write(bytes))
        }
        return MockResponse().setResponseCode(206)
            .setHeader("ETag", etag)
            .setHeader("Content-Range", "bytes $start-${bytes.size - 1}/${bytes.size}")
            .setBody(Buffer().write(bytes, start.toInt(), bytes.size - start.toInt()))
    }
}
// Disconnect mid-body: MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
// Slow body for cancellation tests: .throttleBody(16 * 1024, 1, TimeUnit.SECONDS)
// (OkHttp 5's mockwebserver3 uses a builder-style MockResponse; same ideas.)
```

---

## O. Production-Readiness Checklist (reusable · configurable · testable · backward-compatible)

- **Reusable:** no host assumptions (no Hilt, no specific `OkHttpClient`, no notification style). `-api` module for consumers.
- **Configurable:** builder for concurrency, retry, network policy defaults, quotas, notification provider, interceptors.
- **Testable:** every I/O boundary is an interface. Clock and dispatchers are injected. A fake ships with the library.
- **Backward-compatible:**
  - Kotlin **explicit API mode**, plus the Kotlin **binary-compatibility-validator** in CI to fail on accidental ABI changes.
  - No `data class` in the public API (adding a property changes `copy`/`componentN` signatures).
  - New capabilities behind `@RequiresOptIn` until stable. Deprecation path WARNING → ERROR → HIDDEN across majors.
  - Room schemas exported and migration-tested. Never ship a destructive migration that drops in-flight downloads.
  - Gate behavior by `Build.VERSION.SDK_INT` (UIDT on 34+, FGS type on 29+). Keep `minSdk` stable within a major.
  - `consumerProguardFiles` ship the keep rules.
- **Production-ready:** metrics via `EventListener`, staged rollout behind a remote flag, kill switch to fall back to
  the old path, documentation of force-stop and OEM limitations, privacy review (what gets logged: never signed URLs with tokens).

---

## P. References

- DownloadManager (platform): https://developer.android.com/reference/android/app/DownloadManager
- WorkManager overview: https://developer.android.com/develop/background-work/background-tasks/persistent
- Long-running workers (`setForeground`): https://developer.android.com/develop/background-work/background-tasks/persistent/how-to/long-running
- User-initiated data transfer jobs: https://developer.android.com/develop/background-work/background-tasks/uidt
- Foreground service types: https://developer.android.com/develop/background-work/services/fgs/service-types
- Android 15 behavior changes (FGS timeouts): https://developer.android.com/about/versions/15/behavior-changes-15
- Background start restrictions for FGS: https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start
- App-specific storage: https://developer.android.com/training/data-storage/app-specific
- Shared media / MediaStore: https://developer.android.com/training/data-storage/shared/media
- Auto Backup (exclusions, `noBackupFilesDir`): https://developer.android.com/identity/data/autobackup
- Reading network state: https://developer.android.com/develop/connectivity/network-ops/reading-network-state
- Notification runtime permission: https://developer.android.com/develop/ui/compose/notifications/notification-permission
- HTTP range requests (RFC 9110 §14) and `If-Range` (§13.1.5): https://www.rfc-editor.org/rfc/rfc9110
- OkHttp docs: https://github.com/square/okhttp · MockWebServer: https://github.com/square/okhttp/tree/master/mockwebserver
- Media3 offline downloads (HLS/DASH): https://developer.android.com/media/media3/exoplayer/downloading-media
- Kotlin library API guidelines: https://kotlinlang.org/docs/api-guidelines-introduction.html
- Binary compatibility validator: https://github.com/Kotlin/binary-compatibility-validator
- Open-source downloader for comparison: Fetch https://github.com/tonyofrancis/Fetch
- Tink streaming AEAD: https://developers.google.com/tink/streaming-aead

---

## License
Personal / educational project. Design based on the
[FAANG Android System Design](https://github.com/rahulyadav07/FAANG-Android-System-Design) series.
