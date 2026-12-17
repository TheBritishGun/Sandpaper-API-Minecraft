# The Sandpaper contract

Rules a caller of Sandpaper must follow: 1 to 16 for the scheduler and the work pool, 17 to 19 for the settings screen, 20 to 25 for values work, and 26 to 35 for frame spread. Stop at 16 if you only schedule work.

---

## 1. Scheduler calls from another thread

The scheduler uses one lock to protect registrations, bulk cancellations, retime requests, and lane stats from concurrent calls. A registration applies at once and is eligible by the next pump of its lane, also while a frame-spread handle is enrolled. Handle counters can be read from another thread. These calls do not log an off-thread report.

A new thread takes over pumping, silently, once the pumping thread has ended. A nested call on the same lane returns at once and runs nothing. Each scheduler shares one refusal log across its lanes. The first refusal logs at once. Refusals less than 60 seconds after the last log are counted but do not log. The next refusal at or after 60 seconds logs the latest refusal and gives the count if any were suppressed. A nested call on the other lane runs that lane in legacy mode. While a frame-spread handle is enrolled, a nested pump throws IllegalStateException.

For work from any thread, use WorkPool: submit accepts work from any thread, and drainCompleted applies results back on one drain thread, captured and handed over the same way.

## 2. Priority orders jobs; it does not run them past budget

`Priority` is `LOW`, `NORMAL` or `HIGH`, and only orders deferrable jobs against each other. `mustRun` runs a job every period regardless of budget; combine it with `Priority.LOW` for cheap work that must not be late.

## 3. A deferred job's elapsed time can be large

`Tick.sinceLastRunNanos()` may report a long gap when the budget skipped a run; that is not a fault. Integrate against it, never against a per-frame delta.

## 4. Clamp elapsed time before integrating it

A load hitch can hand a job an unusually large elapsed time in one `Tick`. Clamp it to a few periods of your own cadence before using it.

## 5. Split a job the game reads every frame

If code outside the scheduler reads a deferrable job's result every frame, that result is stale on any skipped frame. Give the invariant its own cheap `mustRun` job, and keep the expensive work in a separate deferrable job.

## 6. Choose a cadence by the cost of staleness

Cadence and importance are unrelated. Ask what a reader sees if the value is one period old; that answer is the cadence.

## 7. Slew a control whose effect outlives the decision; never step it

If a job writes state that persists, emits or accumulates longer than its own cadence, slew it toward a target instead of stepping it from a live reading.

## 8. `DONE` cancels a sliced job; it does not pause it

Returning `Step.DONE` retires the job. To pause and resume instead, call `Handle.setPaused`: it keeps the job's cost average, deferral count, run count and peak cost, where cancelling and re-registering reset them.

## 9. Return `MORE` only with work in hand; return `YIELD` while waiting on anything external

`Step.MORE` is stepped again immediately, as long as the budget lasts. `Step.YIELD` waits for the next pump; use it whenever the next step depends on a load, an empty queue or another thread.

## 10. Do not `YIELD` before a step's cheap rejects

Return `Step.YIELD` only once a step is committed to real work, not on its first guard.

## 11. On teardown, cancel before you revert

Call `Scheduler.cancelAllFor(owner)` to stop every job under one owner on every lane; it is safe to call from inside your own job and returns the count stopped. Call `WorkPool.cancelAllFor(owner)` as well, to drop that owner's queued and finished pool work. Use one stable owner string per consumer, paired with a namespaced `JobSpec.withLabel`.

`WorkPool.cancelAll()` drops every owner's work; call it only if you own that `WorkPool`.

## 12. Labels are not unique

Two jobs may share a `JobSpec.withLabel` label. A tool that aggregates by label must sum matching entries, not overwrite one with another.

## 13. Read the counters together

- `Handle.runs()` proves a job ran, even one with no visible output.
- `peakCostNanos()` beside `averageCostNanos()` tells "cheap, sometimes expensive" from "always expensive".
- `overruns()` beside `deferrals()` separates a job that does not fit from one that keeps catching up. Both compare against the time a job was actually given: a sliced job's starvation chunk, and a `mustRun` job entered on an already-emptied lane, run outside the budget and are never counted as an overrun.
- `registrationIndex()` tells same-labelled jobs apart. Pass it to `Stagger.forNanos` to phase your own sub-work; never to `Stagger.forPumps`.

`CoreLog.setVerbose(true)` makes `Scheduler` print one row per job per lane, every five seconds.

## 14. `hasTimeLeft()` reads a snapshot; it is not a countdown

It answers the same thing on every pass of one entry; never loop on `while (tick.hasTimeLeft())`. `Tick.remainingNanos()` changes only between entries. A sliced job does one batch per step and returns. A periodic job that loops sizes its batch against the figure it was handed, or derives its own deadline as `System.nanoTime()` plus it, which only holds if your own scheduler runs on `System::nanoTime`.

`Tick.overBudget()` is true only in a `mustRun` job. Do the smallest useful unit and return.

## 15. `Lane.RENDER` pumps when the HUD is drawn, and on a menu screen with no world

In a world it pumps once a frame when the HUD is drawn, and takes zero pumps while the HUD is hidden; the pause, inventory and map screens still pump it. With no level loaded, from version 1.0.2, it is pumped once a frame by a screen hook (the title screen and every other menu), with a budget of the render share (one third by default) of a 60 frames a second frame, never above `renderCeilingMicros`, and the floor only once the menu already runs over 60 frames a second; `-Dsandpaper.menuPump=off` turns that hook off. It still takes zero pumps under the Mojang splash and the resource reload (an overlay, not a screen) and under a loading screen once a level is loaded without a HUD. Frames keep presenting throughout: a RENDER job does not slow down, it stops, and nothing counts or reports the gap.

- `mustRun` on `Lane.RENDER` means every frame a pump happens (the HUD is drawn in a world; a menu screen with no world, unless `-Dsandpaper.menuPump=off`), not every displayed frame; there is no pump under the splash, the resource reload, a hidden HUD or a loading screen with a level, so an invariant that must hold through those, or a null world check, belongs on `Lane.TICK` instead.
- Do not read a RENDER job's `runs()`, or a RENDER lane pump count, as liveness or a deadline.
- A `Cadenced` value is stale on the first frame after the HUD returns or a world loads; that is expected.
- Retime a RENDER job with `Handle.setPeriodPumps` or `setPeriodMillis`. A cancelled and re-registered job waits for the lane's next pump, and loses its counters.

## 16. `withStarvationMillis` is a floor on a deferrable job, exact on a sliced one

A deferrable job's declared value scales by 1.0 to 1.5 at registration; ask for the latest escalation you can tolerate divided by 1.5, not the number you want to see. Zero is unaffected. A sliced job's starvation chunk uses the declared value unscaled, and `JobSpec.DEFAULT_STARVATION_NANOS` scales the same way when a job never calls this method.

## 17. Contribute a settings page through `SettingsContributor`

The public surface is exactly `SettingsContributor`, `SettingsPage`, `SettingsGroup` and `OptionSpec`, in `dev.sandpaper.api.settings`. `dev.sandpaper.client.gui` and its `options` package (`AeroConfigScreen`, `AeroPainter`, `AeroSurface`, `AeroGameSurface`, `SettingsContributions`, `Opt`, `OptPage`) are private and may change at any time; do not depend on any of it.

Implement `SettingsContributor` with a no-argument constructor and name the class under the `sandpaper-settings` entrypoint in your `fabric.mod.json`; Sandpaper asks the loader for it each time the screen opens.

- Sandpaper's own pages draw first, then contributors sorted by mod id; a page id used twice drops the later one and logs it.
- Constructing your class, calling `pages()` and reading the pages you return happen inside one guard: a throw there costs only your section. After the screen opens, each button, listener, availability check and sink instead runs inside its own guard.
- `pages()` and `save()` run on the client thread and must not block or open a screen. A `Button`'s `action` may do either: it runs later, on a click.
- One keybind, `key.sandpaper.open_settings` (category `sandpaper:main`), opens the screen for every contributor; add no keybind of your own for it.

## 18. `OptionSpec` describes a row; it does not draw it

`OptionSpec` is sealed to eight kinds: `Toggle`, `IntSlider`, `FloatSlider`, `IntField`, `Choice`, `Text`, `Colour` and `Button`. An exhaustive switch over it outside this package needs a new branch if a ninth kind ever ships.

- `available()` is on every kind and is asked continuously; return `true` for a row you never disable.
- `showing` is on every kind but `Button`, so one row can display a value another row is about to take.
- There is no text-only row; use a `SettingsGroup` for a heading.
- `IntSlider` and `FloatSlider` take a `label` function for their own readout; a null one draws the bare number.
- `IntSlider` clamps an out-of-range value; `IntField` refuses one instead, at commit.
- `Button`'s `action` runs unstaged, before any sink has run; opening a screen from it drops every pending edit on the current one.

## 19. Nothing is written until Apply

Sinks run, then `save()` runs once per contributor, when the reader presses Apply or Done. Escape commits nothing.

- An availability rule cannot read another row's staged value from your config; track it yourself, from that row's change listener, into a field of your own.
- Every staged value settles to a fixed point before any availability rule is asked.
- The staging sweep stops once nothing changes, and guards against re-entering itself. It gives up at a ceiling of at least 13 passes (higher on a page with many availability rules) if a supplier keeps disagreeing with what it was last told; a contributor that reaches it is logged and left half-staged, still usable.
- Return `false` from `save()` on a failed write; the screen stays open rather than closing over a lost setting.
- `Opt.Value.set` refuses a null value with `NullPointerException` on `Bool`, `Text` and `Colour` rows, as its first statement, before any state change and before any listener runs. A `Cycle` row refuses a null value, or a value that is not one of its choices, with `IllegalArgumentException`, before any state change. Both messages name the row.
- `Ints.set` and `Floats.set` keep their behavior: they ignore null, `Floats` also ignores a non-finite value, and both clamp to their bounds.
- The refusal reaches no consumer call site. The six consumers of `sandpaper` hold 0 `Opt.Value.set` callers. Inside the tree every caller passes a non-null value or sits under a null guard.

## 20. `ValuesJob` is a periodic callback of five primitives

`ValuesJob` is a functional interface for periodic work. Its method receives five primitive components, not a `Tick` object. Pass it only to `Scheduler.registerValues`, and call it on the pumping thread only.

## 21. `ValuesStep` is a sliced callback of five primitives

`ValuesStep` is a functional interface for sliced work. Its method receives five primitive components and returns a `Step`. Rules 8, 9 and 10 apply to the return value. A `null` return is read as `Step.YIELD`.

## 22. `Scheduler.registerValues(JobSpec, ValuesJob)` registers periodic values work

It registers periodic values work on the pumping thread. The scheduler calls the callback directly and builds no `Tick` for the call. The counters keep the meaning of rule 13.

## 23. `Scheduler.registerSlicedValues(JobSpec, ValuesStep)` registers sliced values work

It registers sliced values work on the pumping thread. It takes the same direct road as rule 22. Its step returns are handled as rule 8 (`DONE`), rule 9 (`MORE` and `YIELD`) and rule 10 state.

## 24. `Scheduler.tickValuesEngaged()` counts direct values calls

It is a pumping-thread read of the number of direct values dispatches across all lanes of one scheduler. A direct call counts even when the callback throws. A read from another thread is logged once, as rule 1 does for its other checked calls.

## 25. Values dispatch road

Values work always takes the direct road of rule 22, so no startup property selects it.

## 26. `FramePart` runs one indexed part of a batch

`FramePart` is a functional interface with one method, `boolean tryRun(int partIndex)`. Pass it only to `Scheduler.registerFrameSpread`. The scheduler attempts parts in ascending index order on the owner thread, and each part commits only once. Return `true` to commit the part and advance the index. Return `false` to yield the same index to a later matching lane pump. A throw before commit leaves that index safe to retry as well. Stage results until your own commit point when partial visibility would be incorrect. Only bounded, deferrable work belongs in this API.

## 27. `FrameSpreadHandle` controls one reusable batch

`Scheduler.registerFrameSpread` returns a `FrameSpreadHandle`, which extends `Handle`. A final `true` makes the registration dormant; it does not cancel it. A dormant registration keeps its callback and its last late result. `rearm()` starts a new batch on the same registration: it returns `false` while a batch is active, while a callback is in progress, or once the handle is cancelled, and `true` only for a dormant handle. A successful rearm resets part progress, the late result, engagement and retry marks, and belongs to the next matching pump, even when called from inside another callback. `isLate()` reports whether the batch missed its limit of eligible lane pumps; the result stays set through completion until a successful rearm clears it. Both calls are owner-thread only; a foreign thread is refused with `IllegalStateException` (rule 33). The inherited controls keep sliced semantics (rule 32).

## 28. `Scheduler.registerFrameSpread(JobSpec, int, int, FramePart)` registers a batch

It registers `parts` indexed parts on the spec's lane, paced over at most `maxPumps` eligible lane pumps. `parts` and `maxPumps` must be positive; a null spec or work, or a nonpositive count, throws before the call claims an owner, consumes a registration index or publishes work. The first matching pump may begin service. Register from the owner thread outside a pump or inside a pump callback, or from any thread while the scheduler has no live owner; the first registration enrolls its caller as the exclusive owner (rule 33).

## 29. A spread deadline counts lane pumps, not displayed frames

Opportunities count only on the batch's own lane, starting at the first matching pump after registration or rearm. `Lane.TICK` counts ticks. `Lane.RENDER` counts HUD pumps in a world and menu pumps with no world, and takes zero pumps while the HUD is hidden, under an overlay, or under a loading screen with a level and no HUD (rule 15); a displayed-frame promise needs an integration that owns one pump per displayed frame. An eligible pump counts even at zero budget. A batch paused at pump admission does not age. A pause or cancel during a callback prevents further service while it holds. The scheduler cannot infer missing host pumps; a miss reports late and permits catch-up, it does not skip work or promise progress while a lane is stopped or an input never becomes ready.

## 30. Pacing budget and retry

Each batch holds a stable phase `0 <= phase < maxPumps` from its registration order. After `p` eligible pumps, capped at `maxPumps`, the cumulative target is `((long) p * parts + phase) / maxPumps`; an attempt requires `partIndex < target`. The target starts at zero and reaches `parts` at `maxPumps`. Parts run in the existing round-robin sliced drain, at most one part per entry visit, with elapsed cost debited after each attempt and the existing per-pump step cap. A `false` return yields the index to a later pump and is not attempted again on the same pump. A throw uses the existing three-strike policy and `neverDrop`: the final failure cancels a normal job, and a kept job retries the same index on a later pump. A late, unfinished batch can also use later positive residual budget up to its target.

## 31. A miss reports late and shares one free step

When the `maxPumps`-th eligible pump ends with parts outstanding, the batch is marked late once and joins an overdue queue. Completion within the limit is on time. Later qualifying pumps grant at most one outside-budget step per lane pump, shared with the legacy sliced starvation service; when both have a candidate, the grant alternates between them. The first eligible overdue batch is served and moves to the tail of the queue if unfinished; paused, cancelled, dormant, already-attempted, yielded and failed entries are skipped for that pump. Each grant counts in the lane's `freeChunks`. `isLate()` stays true through completion until rearm.

## 32. Inherited controls keep sliced semantics

A `FrameSpreadHandle` is a sliced registration. `cancel()` and `setPaused(boolean)` are safe from any thread, as on `Handle`; cancel reaches pending, active and dormant registrations, and so do `cancelAllFor` and `cancelAll`. The run counters read as on a sliced job. Periodic priority, `mustRun`, retiming with `setPeriodMillis` or `setPeriodPumps`, and millisecond deadline escalation do not schedule a spread batch. `expedite()` throws `IllegalStateException`, as on any sliced handle.

## 33. Strict owner enrollment and dead-owner handover

The first `registerFrameSpread` enrolls its caller as the exclusive owner. While a spread handle is enrolled, a foreign pump or registration through any entry point, and a reentrant or overlapping pump, throw `IllegalStateException` before lists, clocks or indices change; the same owner check guards the bulk cancellation paths. Such a call is refused, not logged. Individual handle `cancel()` and `setPaused` remain available from another thread. A registration or rearm from the owner inside a callback keeps the same owner. When the owner thread has ended, a quiescent boundary lets a new thread claim ownership; a live owner is never displaced. When the last spread registration is cancelled and swept, a foreign pump is logged as rule 1 states instead of refused.

## 34. Lifetime counters

`frameSpreadEngaged()`, `frameSpreadLate()` and `frameSpreadCompletedParts()` are owner-thread lifetime reads across all lanes of one scheduler, with saturating counts. Engaged counts one per batch when its paced target is first evaluated, even if no part runs that pump. Late counts one per batch that misses its limit. Completed parts counts `true` commits. A foreign read throws `IllegalStateException` (rule 33); before any owner exists the read returns zero. `LaneStats` keeps its public shape and `tickValuesEngaged` keeps its meaning.

## 35. Frame-spread road

Every frame-spread batch is paced as rules 28 to 31 state, so no startup property selects the road.

## 36. The background worker pool takes every processor but one, at normal priority, with no upper cap

From version 1.0.2, `Background.threads()` and `WorkPool.defaultThreads()` return the processor count minus `Background.HEADROOM` (1, left for the render thread), never below one. `Background.PRIORITY` is `Thread.NORM_PRIORITY`: a worker below normal made offloaded work slower than the same work on one core. `Background.MAX_THREADS` and `WorkPool.MAX_THREADS` (6) are removed in 1.0.2: a source that names either does not compile against it, and a class built against 1.0.1 keeps the inlined 6. Size by `Background.threads()` and do not assume a ceiling; the settings slider keeps its own maximum of 32. On Windows a guard keeps workers off the render thread's core and follows it (see `RenderCoreGuard`); Windows treats CPU sets as advisory, so this reduces and does not forbid a worker on that core.

## 37. The Vulkan bridge shell answers every call before it owns a device

`dev.sandpaper.api.vk` is the published surface of the shared Vulkan bridge. This rule covers the shell only: the types, the status values and the install point. The shell makes no Vulkan call, imports no `org.lwjgl` type, names no `com.mojang` type, adds no mixin and changes no mixin list.

`VkBridges.current()` returns the one bridge object. Before the client entrypoint installs a bridge, every method of `VkBridge` and of every frame it returns answers `NOT_AVAILABLE`. That is what a dedicated server sees. No class of `dev.sandpaper.client.vk` is on its load path, and every public type of `dev.sandpaper.api.vk` loads with the game, `org.lwjgl` and the client package all refused. `capability()` answers `BackendKind.NONE` with zero limits and queue family -1. `budget()` answers zero bytes.

`VkBridgeInstall.install` captures the calling thread as the render thread, then publishes the bridge. The first install wins and a later call is ignored. A bridge whose class is outside `dev.sandpaper.client.vk` is refused. `VkBridgeInstall.clear()` returns the lookup to the absent bridge.

After install and before a device exists, `status()` answers `NOT_READY` and every create and record method answers `NOT_READY`. The render-thread methods are `client`, `releaseClient`, `createBuffer`, `createStagingRing`, `writeStaging`, `retire`, `drainRetired`, `createCompute`, the frame object and every method of that frame. A call on another thread answers `WRONG_THREAD` and changes nothing. `status`, `backend`, `deviceGeneration`, `capability`, `budget`, `granted` and `pipelineStatus` answer from any thread.

When the device is lost, every status-returning method of `VkBridge` and of the frame answers `DEVICE_LOST`. `frameIndex` and `completedIndex` answer the last good value the bridge read before the loss, or 0 when it read none (rule 40). The other value reads answer their empty value: 0 for `deviceGeneration`, `RecordPoint.NONE`, `BackendKind.NONE`, false for `granted`, and 0 for `availableDeviceLocalBytes()`. The flag is read from the port on every call and is never cleared.

A result whose status is not `OK` carries a null id and allocates nothing. The absent bridge never throws, a null argument included. The installed bridge throws `NullPointerException` for a null argument once the lost check and the thread check both pass.

`VkLimits` holds the byte caps and the client cap. They are the default values of the settings that the buffer package owns.

## 38. Device asks and the capability record

From version 1.1.17 the bridge takes its device-creation asks from one list. `DeviceAsks.request(modId, FeatureAsk)` is legal from any thread, takes a short lock, copies the ask and releases it; it does not call Vulkan. `DeviceAsks.requested` reads the same list. The list is capped at 32 asks per mod and 128 in total; a request past a cap answers `REJECTED_LIMIT`, a name that is empty, longer than 128 characters or holding a control character answers `BAD_ARGUMENT`, and a null argument throws `NullPointerException`. `DeviceAsks.clear()` restarts the list after a device teardown.

`DeviceAsks.merge(DeviceSupport)` is the one merge rule and a pure function of the asks and one card description. It snapshots the asks under the lock, releases the lock, sorts them by name, collapses duplicate names to one ask, and reads the card. An extension the card does not list is left out, a core feature the card does not support is left out, an unknown name is stored and then left out, and a `VULKAN_13_FEATURE` is eligible only when the effective version is Vulkan 1.3 or above, where the effective version is the lower of the instance API version and the card version. The Vulkan 1.3 feature chain and the `maxBufferSize` property are read only when that condition holds, or when `VK_KHR_maintenance4` is enabled for `maxBufferSize`. Every refusal is named in `Merged.leftOut()`. An ask the card cannot meet never fails device creation. `drawIndirectCount` is `AskKind.VULKAN_12_FEATURE` named `drawIndirectCount`.

`Merged` keeps its 3 queue fields, and `DeviceAsks.merge` always sets them to false, -1 and -1. No extra compute queue is asked for or granted.

`Capability` is filled once, at create-device return, and `granted(FeatureAsk)` is true only for a name the created device was made with. Before that fill `granted` is false and the record reports `BackendKind.NONE`. A port that reports a filled `Capability` is a `CapabilityPort`; `status()` answers `OK` and `backend()` names that port's `BackendKind` only after the fill, and a port without one keeps `status()` at `NOT_READY`. `DeviceLimits` carries `drawIndirectFirstInstance`.

The 26.2 hook, its port adapter and the queue index the hook applies live in `port262`: the core API compiles against no `org.lwjgl` class, so a `com.mojang.blaze3d.vulkan` mixin requires the Vulkan jars on the compile classpath.

## 39. The Vulkan compile-only classpath

`libs-compile/` is a real folder beside `libs/`, never a junction, never packed into a jar and never on a run classpath; it holds the LWJGL jars the game ships for that port, for compiling the 26.2 hook and bridge.


## 40. The Vulkan frame model

From version 1.1.20 a bridge built over a `FramePort` answers the frame. `frameIndex()` is the current Blaze3D submit index as a `long`. `completedIndex()` is the GPU timeline counter, read with one `vkGetSemaphoreCounterValue` call and no wait. A failed read returns the last good value, and a lost result sets the lost flag. `recordPoint()` is `NONE` with no current command buffer, `INSIDE_PASS` with a render pass current and `OUTSIDE_PASS` otherwise. The three reads and every record method run on the render thread. Another thread gets `WRONG_THREAD` from a record method, the last good value from a read, and nothing is recorded. Device readiness is computed once per frame and reused by later commands in that frame. The record point is read again for each command and each frame query. The lost-device, availability, ownership, record and destroy checks stay per command.

A record method answers `NO_COMMAND_BUFFER` when there is no command buffer. Inside a pass, `copy`, `barrier`, `dispatch`, `bindCompute` and `fill` answer `INSIDE_RENDER_PASS`. A draw and a bind are legal on either side of a pass. `drawIndexedIndirectCount` answers `NOT_GRANTED` without the `drawIndirectCount` feature, in every state. A negative draw count answers `BAD_ARGUMENT`. The record bodies of the transfer, compute, bind and indirect methods arrive with the buffer and pipeline packages, so a call that passes its guard answers `NOT_READY` until then. `bindGraphicsStorage` and `bindGraphicsUniform` have no guard yet.

`retire` tags a buffer with `frameIndex()` and the device generation. `drainRetired` frees an entry only when `completedIndex()` has reached its tag by an unsigned compare. A fixed frame count never frees a buffer. A drain never blocks and never reads another client's list. An entry from an older device generation is dropped and never destroyed, and a lost device frees nothing. `retire` answers `NOT_OWNER` for another client's buffer and `BAD_ARGUMENT` for a buffer that is already retired. A client holds at most 65,536 entries, and at most 8 clients hold entries at once; a retire past either bound answers `REJECTED_LIMIT`. The port destroys a buffer through `FramePort.destroy` and says whether it can through `FramePort.canDestroy`.

No frame path calls a wait, an idle or a submit. The 26.2 accessor `BlazeEncoderAccess` reads five private encoder fields and holds no logic.

## 41. The Vulkan device capture and the install call

From version 1.1.21 the 26.2 port captures the encoder itself. `BlazeDeviceMixin` runs at the tail of `VulkanDevice.<init>`, after the constructor has built the encoder, and attaches the frame port to the encoder that `createCommandEncoder()` returns. At the head of `VulkanDevice.close()` it runs teardown point 1: `detach()` stops every counter read before the submit semaphore is destroyed, and `VkBridgeInstall.clear()` answers `NOT_AVAILABLE` for every new create. Teardown point 2 stays with the buffer package. A capture or a teardown that fails records an unavailable port and never throws into device creation or close.

The install call runs from the client entrypoint, on the render thread, once, behind `RenderSystem.isOnRenderThread()`: `VkBridgeInstall.install(new LiveBridge(BlazeFramePort.INSTANCE))`. A second call does not replace the first bridge, and a bridge outside `dev.sandpaper.client.vk` is refused. The 26.3 tree installs no bridge until the 26.3 adapter lands.

## 42. The Vulkan bridge buffers, staging and budget

From version 1.1.22 the bridge allocates its own buffers. Every bridge buffer is one `vmaCreateBuffer` on the VMA allocator that Blaze3D already made, reached through the public `VulkanDevice.vma()`. The bridge calls no `vkAllocateMemory`, creates no second allocator, and turns on no buffer device address on that allocator. A create past `maxBufferSize` or `maxMemoryAllocationSize` answers `REJECTED_LIMIT`, a create past the live cap answers `REJECTED_BUDGET`, and neither reaches the allocator. A `CONCURRENT` buffer whose two families are equal is stored exclusive and answers `OK`; a `CONCURRENT` buffer that names a family the card does not have answers `BAD_ARGUMENT`.

The device local hard cap is 256 MiB on a heap of 4 GiB or less and 512 MiB above that. When the card reports `VK_EXT_memory_budget`, the live cap is the lower of the hard cap and the remaining device local bytes less a 64 MiB reserve. `Budget.deviceLocalCapBytes()` is that live cap, `Budget.availableDeviceLocalBytes()` is the cap less the bytes in use, and `Budget` also carries the host visible total and the host visible bytes in use. The `VkLimits` constants are the values in force; the settings that carry them when a settings package lands them are the public fields `vkDeviceLocalCapOnFloorBytes`, `vkDeviceLocalCapAboveFloorBytes`, `vkHostVisibleCapBytes`, `vkStagingRingBytes` and `vkBudgetReserveBytes` on `SandpaperConfig`, clamped in `normalise()` in the shape of `queueCapacity`.

Device-local and host-visible byte totals rise at a successful create and fall when a buffer is
destroyed or its retired entry is drained. The device-local cap still comes from
`liveDeviceLocalCap()` and the host-visible cap still comes from
`VkLimits.HOST_VISIBLE_CAP_BYTES`, and admission counts live buffers only.

Host visible bridge memory shares one 64 MiB total, every staging ring included. A client holds one staging ring, and a zero byte count asks for the 16 MiB default. A ring that would pass the total answers `REJECTED_BUDGET`. `writeStaging` checks the range against the ring and the caller bytes first and answers `BAD_ARGUMENT` outside it; then it follows the outside-pass rule, so a call with no command buffer answers `NO_COMMAND_BUFFER` and one inside a pass answers `INSIDE_RENDER_PASS`. `copy` is a frame call, legal outside a pass only, and it checks the byte range against both buffers.

A host-visible staging buffer is mapped once at create and unmapped once at destroy, and a
create-time map failure answers `NOT_READY` with no buffer id. A lost device keeps the prior
staging `write` refusal, and no staging write maps or unmaps memory.

`client(modId)` records the id it made. Every method that takes a `ClientId` answers `NOT_OWNER` for an id the bridge never made, except the pass-only draw, which names no owned object. A second ask for one mod id returns the same id, a ninth distinct mod id answers `REJECTED_LIMIT` with a null id, and `releaseClient` frees that slot while the client's retired list still drains. The destroy callback of a retired entry frees a real VMA buffer.

A drained buffer leaves `allocated`, a drained staging ring leaves `rings` and can be replaced,
and a released client leaves `released` when no retired list remains.

Teardown point 2 is the 26.2 hook's third injector: after `commandEncoder.destroy()` returns, and before the VMA allocator is destroyed, the port frees every allocation it still holds. It adds no wait of its own.

43. **Vulkan bridge draw recording and host writes.** Indexed draws require an open
    render pass and the graphics pipeline already bound by the current Blaze3D
    pass. A client must not bind a pipeline and must not draw after another
    client changed the pipeline. The vertex format must match the bound buffers.
    Indirect command and count buffers require indirect usage. Indirect commands
    have a stride of 20 bytes. The client must write a device-valid count and
    zero indirect first instances when that feature is not granted. Count draws
    require the drawIndirectCount grant.

    Vertex and index binds are legal inside an open pass with a restore duty.
    Bind, draw and restore are one unbroken block. Before the block ends the
    client puts a Blaze3D binding back through
    `pass.setVertexBuffer(0, <own slice>)` and
    `pass.setIndexBuffer(<own buffer>, type)`. The bridge cannot restore for the
    client (it has no Blaze3D buffer to restore to). Outside a pass these two
    methods need no restore.

    Fill and buffer barriers record outside a pass. Barriers require the
    synchronization2 grant. A host staging write needs no command buffer,
    but the bridge refuses it inside an open pass. The two graphics descriptor
    binds return NOT_GRANTED at every record point after the bridge availability,
    device loss and thread checks. This rule replaces the pass-only draw
    exception and the staging record-point rule in rule 42.

44. Vulkan bridge compute lifetime (contract v1.3).

    After install, a client can queue an owned SPIR-V module before the first
    frame. The render thread checks ownership, byte budget, alignment, magic,
    and descriptor limits. The worker sandpaper-vk-pipeline owns the new Vulkan
    objects until it publishes a result for the live device generation.
    pipelineStatus returns NOT_READY while the request is pending and OK after
    publication. A compute bind uses push descriptors in layout order. A compute
    dispatch runs outside the pass on Blaze3D's current command buffer.

    The bridge holds at most 64 pending requests in total and 8 for one client,
    at most 32 entries for one client and 256 live pipelines in total, and at most
    16 MiB of queued module bytes; a request past a count answers REJECTED_LIMIT
    and one past the byte cap answers REJECTED_BUDGET. A request whose client is
    gone, whose device generation changed or whose build failed publishes no
    entry, so pipelineStatus answers NOT_OWNER for it.
    A client that needs the cause reads deviceGeneration before its request and again after NOT_OWNER.
    A different value means that the device generation changed, and the client queues the module again.
    An equal value means that the build failed or the client is gone.
    A second read of 0 means that no usable device is present; the client then reads status and queues the module again only when status answers OK and the generation it reads is not 0.
    Two requests with equal
    module bytes and an equal descriptor layout in one device generation share
    one pipeline, and that pipeline is destroyed after its last entry. A released
    client's pipelines are retired by frame and generation like retired buffers,
    and a later drainRetired destroys each completed one.

    At close point 1, the bridge sets closing before it joins the worker.
    Closing admits no new creates. The worker destroys an unpublished result
    and its layouts on the live device before it exits, unless the device is
    lost. A queued module answers DEVICE_LOST. The join ends as soon as the
    worker exits. The bound is 10000 ms. A join over 300 ms logs one measured
    PIPELINE_JOIN_MS line. An expiry logs PIPELINE_BUILD_HUNG once, seals the
    bridge lost for the session, and lets Blaze3D continue closing. It cannot
    cancel the in-flight Vulkan call. The late worker makes no further calls.
    There is no join on the frame path and no new GPU wait.

    At close point 2, after the encoder drains and before the allocator goes,
    the usable device's published pipelines, pipeline layouts and descriptor
    set layouts are destroyed in child-before-parent order. A lost bridge
    drops its Java records instead. The bridge makes no calls after point 2.

    Vertex and index binds record inside a pass only. The client must restore
    Blaze3D's bindings before its bind, draw and restore block ends. The bridge
    has no block end point or detector and makes no restore calls. This replaces
    the outside-pass allowance in rule 43.

    The headless cases are PipelineThreadTest, PipelineLifetimeTest,
    GraphicsStubsNotGrantedTest, FillOutsidePassOnlyTest and
    VertexIndexRestoreOrderTest. The client owns the unrestored-bind case.

### 26.3 Vulkan port

The 26.3 tree compiles only the RenderPearl Vulkan port. The 26.2 tree compiles only
the Blaze3D port. The port source folders do not coexist in one tree or one mod jar.
The client loads only the Vulkan mixin config built for its game version.

26.3 selects a Vulkan 1.2 or newer device. Its create hook replaces the immutable
feature set with a copy that adds only supported asks. A returned device gives a
capability record with backend VULKAN_26_3. Unknown features stay ungranted.
The game ships LWJGL 3.4.3. The compiler copies are not part of either output jar.
RenderPearl orders uniforms as COMBINED_IMAGE_SAMPLER, UNIFORM_BUFFER, then
TEXEL_BUFFER. Do not reuse the 26.2 binding order.

The 26.3 adapter installs the bridge in the client and attaches the encoder. Both
ports now serve one public interface, so a consumer sees the same calls on 26.2
and 26.3. The install runs once, on the render thread, behind the render thread
guard, and a second install cannot replace it.

### 26.3 frame, buffer and compute adapter

The 26.3 adapter is the `port263` package. It holds the device capture, the frame
reads, the buffer port, the record port and the compute port. The registry, the
retire list, the budget, the guards and every status answer stay common code.

Measured differences from 26.2, each read from the 26.3 client bytes:

1. `VulkanDevice.close()` closes the checkpoint extension, then destroys the
   command encoder, then destroys the VMA allocator, then destroys the device,
   then closes the instance. Teardown point 1 runs at the head of `close`. Point
   2 runs after the encoder destroy and before the allocator destroy.
2. `VulkanCommandEncoder.destroy()` waits on the graphics queue, closes the
   destruction queue, destroys the command pools, then destroys the submit
   semaphore. The head hook therefore stops every counter read first.
3. The submit semaphore is a timeline semaphore. Its initial value is the submit
   index minus one, and the encoder holds `currentSubmitIndex` as a 64-bit long.
   RenderPearl only waits on that semaphore with `vkWaitSemaphores`. The bridge
   adds the non-blocking `vkGetSemaphoreCounterValue` read, the same call the
   26.2 port uses, so the frame path still waits on nothing.
4. A render pass is current when `currentRenderPass` is not null and a command
   buffer is open when `currentCommandBuffer` is not null. The five encoder
   fields keep their 26.2 names, and the port reads them through one accessor.
5. The allocator is `VulkanDevice.vma()`, public. The device is
   `VulkanDevice.vkDevice()`, public. The encoder is reached through the public
   `createCommandEncoder()`. No access widener and no second device is needed.
6. RenderPearl pushes descriptors with `KHRPushDescriptor.vkCmdPushDescriptorSetKHR`
   in its own pass, so the bridge uses the same LWJGL call and no descriptor pool.
7. The 26.3 uniform order is COMBINED_IMAGE_SAMPLER, UNIFORM_BUFFER, TEXEL_BUFFER
   with ordinals 0, 1 and 2. The 26.2 order starts at UNIFORM_BUFFER 0. The
   bridge maps a descriptor by its kind name, never by ordinal, and the port
   records the 26.3 ordinals it was built against.
8. The 26.3 base feature set requires `VK_KHR_synchronization2`,
   `VK_KHR_push_descriptor` and the `synchronization2` feature. It does not ask
   `drawIndirectCount`, so the count draw is recorded only when the bridge's own
   ask is granted, exactly as on 26.2.
9. The buffer port uses the same VMA numbers RenderPearl passes: usage 8 or 9,
   the host access flag 0x400, and exclusive sharing by default.

The new headless cases are PearlDeviceShapeTest and PearlPortShapeTest. The
Minecraft tier adds PearlEncoderTargetTest. The 26.3 tree also runs the package
3 to 5B common cases, including the lifetime cases of rule 42.

### The optional batch handoff

The typed batch call is optional and package private. A client keeps the calls it has. A bridge that does not offer the batch owner answers `NOT_READY` with the failed record index `-1` and makes no port call. An absent owner is a compatible absence, not an error, and the client sees the same results as before the call existed.

A batch descriptor row names one set of one pipeline layout. A push row writes the set to the command buffer with the push descriptor call and binds nothing. An ordinary row writes the set once into one pool set, and the emitter binds that set once. A descriptor element is checked against the live key kind, the buffer or image usage, the range and the subresource bounds. A record that cannot prove one element refuses the whole batch with one result: `BAD_ARGUMENT` or `REJECTED_BUDGET`. The batch emits nothing and consumes nothing.

### The host sampler map

The v1.4 wire carries owned sampler keys only, so a host sampler never enters a batch. A consumer that wants the host state reads the six public getters and applies this fixed map.

| `SamplerDesc` field | Host source | Exact rule |
|---|---|---|
| `minFilter` | `getMinFilter` | Same enum value. |
| `magFilter` | `getMagFilter` | Same enum value. |
| `mipFilter` | none, derived | LINEAR when `getMaxLod().orElse(1000.0) > 0.25`, else NEAREST. |
| `addressU` | `getAddressModeU` | Same enum value; the host domain is REPEAT or CLAMP_TO_EDGE. |
| `addressV` | `getAddressModeV` | Same enum value. |
| `addressW` | none, struct default | Always REPEAT. |
| `minLod` | none, struct default | Always 0.0. |
| `maxLod` | `getMaxLod` | `Math.max(0.25f, (float) getMaxLod().orElse(1000.0))`. |
| `compareEnable` | none, struct default | Always false. |
| `compareOp` | none, struct default | Always `CompareOp.NEVER`. |

The map returns either the exact descriptor or one of two refusal names: `REFUSE_HOST_ANISOTROPY` when `getMaxAnisotropy() > 1`, and `REFUSE_HOST_LOD_RANGE` when the mapped `maxLod` is not finite. It never clamps, substitutes or returns a partial descriptor.

### Descriptor capacity and the atomic refusal

The typed version capacity is 8. A batch that cannot reserve one typed version returns one result: `REJECTED_BUDGET`, reason `OUT_OF_MEMORY`, the failed record index of the `BIND_DESCRIPTORS` record, and `consumed` false. The batch emits no command and writes no descriptor. Every reservation of the batch is released, not only the failing record. The failed scope is not consumed, so the client may resubmit the same batch unchanged after the host completion proof advances past the last uses that pin its rows. The bridge adds no wait to advance that proof.

### The image layout fact

The layout fact is one value for the whole image: an `ImageLayout` ordinal, or UNKNOWN. It starts at UNDEFINED.

A full-range barrier sets the new layout. A barrier over a smaller range sets UNKNOWN. Full range means the aspect bits equal every aspect of the format, the mips cover 0 to `mipLevels`, and the layers cover 0 to `layers`.

An UNKNOWN layout is refused by the existing checks: a copy, a barrier with a named old layout, a clear and a descriptor element each refuse it. Recovery is a full-range barrier from UNDEFINED.

Open item: `v1.3 AccessUse` has no vertex or index read. This text names it and adds no API alias and no implicit mapping.

## 43. The Vulkan mixin load boundary

Mixin refuses to load an ordinary class from the package that a mixin config names. It matches that package with `String.startsWith`. So each `sandpaper-vk.mixins.json` names a package that holds mixins and nothing else, as `dev.sandpaper.mixin` does for the main config.

- The 26.2 config names `dev.sandpaper.client.vk.port262.mixin`. It holds `BlazeCreateMixin`, `BlazeDeviceMixin` and the accessor interface `BlazeEncoderAccess`.
- The 26.3 config names `dev.sandpaper.client.vk.port263.mixin`. It holds `PearlCreateMixin`, `PearlDeviceMixin` and the accessor interface `PearlEncoderAccess`.
- Every ordinary class stays outside that package. An ordinary class may name an accessor interface for a cast and no other mixin.
- Mixin copies each handler into its target class in another package. A handler reaches only public classes and public members. The public entry points are `BlazeCreateHooks` and `BlazeDeviceCapture` on 26.2, and `PearlPort` and `PearlDeviceCapture` on 26.3.
- `defaultRequire` and `remap = false` remain unchanged. The extra queue hook on both lines selects `INVOKE_ASSIGN` on `VulkanPhysicalDevice.queueFamilyCreateInfoMap()` in the private `createDevice` overload. It requires and allows exactly one match, uses the handler's map type to select the local, and replaces the map before its first game load. The handler on each line returns the map unchanged (`BlazeCreateHooks.extraQueue`, `PearlPort.queues`), so it adds no queue. It does not run on an exception handler path.

A capture fault empties the frame port record: no capability, no grant, backend NONE and status NOT_AVAILABLE. A create that throws before its return hook leaves a plan in a thread local. The next head clears it before any hook reads it.

The Vulkan 1.3 features struct is tagged with `VK13.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES`. Each struct tag the bridge writes is the LWJGL constant of its struct.

The headless cases are MixinPackageHoldsOnlyMixinsTest, MixinHandlerAccessTest and MixinLoaderBoundaryTest. The struct table case is VulkanStructTableTest. The capture and create cases are BlazeCaptureFaultTest and BlazeCreateExitTest on 26.2, and PearlCaptureFaultTest and PearlCreateExitTest on 26.3. MixinTransformedVerificationTest applies the built mod jar to the real backend, device and encoder. A separate JDK 25 process checks them with `-Xverify:all` and ASM without starting the game. It proves the accessor identity and the position of the one queue hook call. The first real client start must still show the three mixins applied with no `IllegalClassLoadError`, `IllegalAccessError` or `VerifyError`.
