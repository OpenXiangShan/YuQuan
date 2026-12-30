/***************************************************************************************
 * Copyright (c) 2026 Beijing Institute of Open Source Chip (BOSC)
 * Copyright (c) 2026 Institute of Computing Technology, Chinese Academy of Sciences (ICT, CAS)
 * YuQuan is licensed under Mulan PSL v2.
 * You may obtain a copy at http://license.coscl.org.cn/MulanPSL2
 * THIS SOFTWARE IS PROVIDED ON AN "AS IS" BASIS, WITHOUT WARRANTIES OF ANY KIND.
 ***************************************************************************************/
package OpenMc.sim

import chisel3._
import chisel3.util._
import OpenMc.{AXI_PARAM, NativePrefetchStore, NativeCachePrefetchPort}

class PrefetchBankView extends Bundle {
  val safe = Bool()
  val open = Vec(32, Valid(UInt(16.W)))
}

// Observe grants strictly before the binding edge. Row hits need no ACT.
// Clear both bits on token reuse, even if another channel grants on this edge.
class PrefetchBindPhase(channels: Int) extends Module {
  val io = IO(new Bundle {
    val issue = Flipped(Valid(UInt(8.W)))
    val act = Flipped(Vec(channels, Valid(UInt(8.W))))
    val rd = Flipped(Vec(channels, Valid(UInt(8.W))))
    val bindIndex = Input(UInt(8.W))
    val actSeen = Output(Bool())
    val rdSeen = Output(Bool())
  })
  private val clear = Mux(io.issue.valid, UIntToOH(io.issue.bits, 256), 0.U(256.W))
  for ((ports, seen) <- Seq(io.act -> io.actSeen, io.rd -> io.rdSeen)) {
    val history = RegInit(0.U(256.W))
    val set = ports.map(g => Mux(g.valid, UIntToOH(g.bits, 256), 0.U(256.W))).reduce(_ | _)
    history := (history | set) & ~clear
    seen := history(io.bindIndex)
  }
}

class BankIssueEvents extends Bundle {
  val hintIndex = UInt(8.W)
  val normalWaitSpecDataBus = Bool()
  val normalWaitSpecTiming = Bool()
  val specPreRowRevisit = Bool()
  val normalCmdWaitAfterSpec = Bool()
  val normalCasWaitAfterSpecRd = Bool()
  val normalWaitSpecBank = Bool()
  val specPre = Bool()
  val specAct = Bool()
  val specRd = Bool()
  val promotedRd = Bool()
  val specYield = Bool()
  val specWait = Bool()
  val ordinaryBehindSpec = Bool()
  val specOccupied = Bool()
  val orderedDrain = Bool()
}

class PrefetchEvents extends Bundle {
  val issueIndex = UInt(8.W)
  val normalWaitSpecDataBus = UInt(16.W)
  val normalWaitSpecTiming = UInt(16.W)
  val bindIndex = UInt(8.W)
  val inflightBindLeadCycles = UInt(32.W)
  val readyHitLeadMcCycles = UInt(32.W)
  val specPreRowRevisit = UInt(16.W)
  val normalCmdWaitAfterSpec = UInt(16.W)
  val normalCasWaitAfterSpecRd = UInt(16.W)
  val normalWaitSpecBank = UInt(16.W)
  val bindBeforeAct = UInt(16.W)
  val bindAfterAct = UInt(16.W)
  val bindAfterRd = UInt(16.W)
  val bindPhaseUnknown = UInt(16.W)
  val unusedSpecRd = UInt(32.W)
  val bindLead0To4 = UInt(16.W)
  val bindLead5To8 = UInt(16.W)
  val bindLead9To16 = UInt(16.W)
  val bindLead17To32 = UInt(16.W)
  val bindLead33To64 = UInt(16.W)
  val bindLead65To128 = UInt(16.W)
  val bindLead129To256 = UInt(16.W)
  val bindLeadOver256 = UInt(16.W)
  val specPre = UInt(16.W)
  val specAct = UInt(16.W)
  val specRd = UInt(16.W)
  val promotedRd = UInt(16.W)
  val specYield = UInt(16.W)
  val specWait = UInt(16.W)
  val ordinaryBehindSpec = UInt(16.W)
  val specOccupied = UInt(16.W)
  val orderedDrain = UInt(16.W)

  val bankConflictDrop = UInt(16.W)
  val bankOpenHitIssue = UInt(16.W)
  val bankIdleMissIssue = UInt(16.W)
  // End-to-end ordinary MC service, mixed-source and all paths.
  val readFirstLatencyCycles = UInt(32.W)
  val readFirstLatencySamples = UInt(16.W)
  val readLastLatencyCycles = UInt(32.W)
  val readLastLatencySamples = UInt(16.W)
  val readLatencyTrackingDropped = UInt(16.W)
  val readLatencyUntrackedBeats = UInt(16.W)
  val readLatencyUntrackedLast = UInt(16.W)
  val readLatencyUnsafeCycles = UInt(16.W)
  // Actual decoded DFI commands, all traffic, sampled on MC clock enable.
  val physicalReadCommands = UInt(16.W)
  val physicalWriteCommands = UInt(16.W)
  val physicalActivateCommands = UInt(16.W)
  val physicalPrechargeCommands = UInt(16.W)
  val physicalRefreshCommands = UInt(16.W)
  val received = UInt(16.W)
  val admitted = UInt(16.W)
  val admissionDrop = UInt(16.W)
  val duplicate = UInt(16.W)
  val issued = UInt(16.W)
  val readyHit = UInt(16.W)
  val inflightBind = UInt(16.W)
  val unusedEvicted = UInt(16.W)
  val unusedExpired = UInt(16.W)
  // Candidate removals by expiration, disable, pressure, or replacement; once per slot per cycle.
  val candidateDropped = UInt(16.W)
  val discardedOnReturn = UInt(16.W)
  val writeInvalidated = UInt(16.W)
  val retryBoundRead = UInt(16.W)
  // Demand classification and timing observations. These are pulses/samples only;
  // the AXI datapath remains transparent and the top-level XSPerf backend accumulates them.
  val normalUpAr = UInt(16.W)
  val normalDownAr = UInt(16.W)
  val boundWaitCycles = UInt(32.W)
  val prefetchIssueToReturnCycles = UInt(32.W)
  val prefetchReturnSample = UInt(16.W)
  val boundWaitSample = UInt(16.W)
  // Disjoint admission reject reasons (duplicate takes precedence over rejection).
  val rejectDisabled = UInt(16.W)
  val rejectNormalRead = UInt(16.W)
  val rejectNormalWrite = UInt(16.W)
  val rejectBackendBusy = UInt(16.W)
  val rejectNoCredit = UInt(16.W)
  val rejectConflict = UInt(16.W)
  val candidateBusyDrop = UInt(16.W)
  val candidateSuperseded = UInt(16.W)
  val speculativeOfferStall = UInt(16.W)
  val normalArBlockedByPrefetch = UInt(16.W)
  val normalRBlockedByLocal = UInt(16.W)
  val idleEligibleCycles = UInt(16.W)
  val backendIdleCycles = UInt(16.W)
  val backendUnsafeChannelCycles = UInt(16.W)
  val normalReadBusyCycles = UInt(16.W)
  val normalWriteBusyCycles = UInt(16.W)
  val candidateLiveCycles = UInt(16.W)
  val speculativeInFlightCycles = UInt(16.W)
}

object PrefetchReadCache {
  // Reserve only a disjoint tail, not the whole high-bit half. SimTop's device
  // and CPU ID ranges together legitimately produce ordinary 18-bit IDs.
  val MaxEntries = 256
  val InternalIdBase: BigInt = (BigInt(1) << AXI_PARAM.AXI_IDW) - MaxEntries
}

/** Controller-local clean prefetch store. No speculative R leaves this module.
  *
  * The final 256 internal AXI IDs are reserved for speculative returns. The
  * caller must prove its ordinary ID ranges end before that tail. An issued slot cannot be
  * replaced until its complete R burst has drained, even if poisoned.
  *
  * Local read hits are permitted only when this ID has no older normal read.
  * A bound read is held until the full line is available; a write/error-poisoned
  * fill causes the bound request to be replayed through the ordinary read path.
  * Disable poisons every outstanding speculative fill until its last return.
  */
class PrefetchReadCache(
  entries: Int = 256,
  maxInFlight: Int = 8,
  normalSlots: Int = 64,
  writeSlots: Int = 32,
  lifetime: Int = 4095,
  cacheEntries: Int = 0,
  cacheWays: Int = 1,
  externalNativeStore: Boolean = false,
  bankAware: Boolean = false
) extends Module {
  require(entries >= 2 && entries <= PrefetchReadCache.MaxEntries && isPow2(entries))
  require(maxInFlight > 0 && maxInFlight <= entries)
  require(normalSlots >= 2 && lifetime > 0)
  private val indexBits = log2Ceil(entries)
  private val idBits = AXI_PARAM.AXI_IDW
  private val lineBits = AXI_PARAM.AXI_ADDRW - 6
  require(indexBits < idBits - 1)
  val io = IO(new Bundle {
    val enable = Input(Bool())
    val up = new YuQuanAxiIO
    val down = Flipped(new YuQuanAxiIO)
    // Disposable scheduler candidate, NOT an AXI AR offer. May be withdrawn
    // before fire when normal work or backend pressure appears.
    val speculative = Decoupled(new YuQuanAxiAddrBits)
    val promoted = Output(Valid(UInt(8.W)))
    val banks = Option.when(bankAware)(Input(Vec(2, new PrefetchBankView)))
    val backendIdle = Input(Bool())
    val hint = Flipped(Valid(UInt(AXI_PARAM.AXI_ADDRW.W)))
    val writeAccepted = Flipped(Valid(new PrefetchWriteRange))
    val activeWrites = Input(Vec(writeSlots, Valid(new PrefetchWriteRange)))
    val events = Output(new PrefetchEvents)
    val nativeStore = Option.when(externalNativeStore)(Flipped(new NativeCachePrefetchPort))
  })
  io.events := 0.U.asTypeOf(new PrefetchEvents)
  io.down.aw <> io.up.aw
  io.down.w <> io.up.w
  io.up.b <> io.down.b

  // Completed data has independent residency in native SRAM. These entries
  // only own candidates / speculative IDs; a successful return frees its ID.
  // Production uses only the native per-channel cache arrays. The local
  // implementation is retained for small standalone protocol regressions.
  val completed = io.nativeStore.getOrElse(Module(new NativePrefetchStore(
    entries = if (cacheEntries == 0) entries else cacheEntries, ways = cacheWays, lifetime = lifetime
  )).io)
  completed.enable := io.enable
  completed.invalidate := io.writeAccepted
  completed.fill.valid := false.B
  completed.fill.bits := 0.U.asTypeOf(completed.fill.bits)
  io.events.unusedEvicted := completed.evicted
  io.events.unusedExpired := completed.expired
  // Only completed lines can be retired here; in-flight poisoning is counted at return.
  io.events.unusedSpecRd := completed.evicted +& completed.expired +& completed.invalidated +&
    io.events.discardedOnReturn +& io.events.retryBoundRead

  val free :: candidate :: filling :: Nil = Enum(3)
  val state = RegInit(VecInit(Seq.fill(entries)(free)))
  val lines = Reg(Vec(entries, UInt(lineBits.W)))
  // Only the first return beat needs scratch storage, one per issued credit.
  // No 16 KiB register completion array remains here.
  val scratchBusy = RegInit(VecInit(Seq.fill(maxInFlight)(false.B)))
  val scratchData = Reg(Vec(maxInFlight, UInt(AXI_PARAM.AXI_DATAW.W)))
  val scratchSlot = Reg(Vec(entries, UInt(log2Ceil(maxInFlight).max(1).W)))
  val scratchFree = VecInit(scratchBusy.map(v => !v))
  val allocScratch = PriorityEncoder(scratchFree)
  assert(PopCount(scratchBusy) === PopCount(state.map(_ === filling)),
    "Every issued speculative ID must own exactly one first-beat scratch slot")
  val age = Reg(Vec(entries, UInt(log2Ceil(lifetime + 1).W)))
  val poison = RegInit(VecInit(Seq.fill(entries)(false.B)))
  val error = RegInit(VecInit(Seq.fill(entries)(false.B)))
  val fillBeat = RegInit(VecInit(Seq.fill(entries)(false.B)))
  val cycleTick = RegInit(0.U(32.W))
  cycleTick := cycleTick + 1.U
  val candidateTick = Reg(Vec(entries, UInt(32.W)))
  val issueTick = Reg(Vec(entries, UInt(32.W)))

  val normalValid = RegInit(VecInit(Seq.fill(normalSlots)(false.B)))
  val normalIds = Reg(Vec(normalSlots, UInt(idBits.W)))
  val normalFirstLine = Reg(Vec(normalSlots, UInt(lineBits.W)))
  val normalLastLine = Reg(Vec(normalSlots, UInt((lineBits + 1).W)))
  val normalFree = VecInit(normalValid.map(v => !v))
  val normalFreeIndex = PriorityEncoder(normalFree)
  // Tracking is for same-ID local-hit ordering, never an ordinary-AR credit.
  // If the finite table overflows, pass ordinary traffic unchanged and suspend
  // local hits until all outstanding normal reads drain.
  val normalCount = RegInit(0.U(32.W))
  val opaqueNormal = RegInit(false.B)
  val normalRetire = WireDefault(false.B)

  val localBusy = RegInit(false.B)
  val localReady = RegInit(false.B)
  val localFallback = RegInit(false.B)
  val localFromStore = RegInit(false.B)
  val localReq = Reg(new YuQuanAxiAddrBits)
  val localData = Reg(UInt(512.W))
  val localBeat = RegInit(false.B)
  val boundIndex = Reg(UInt(indexBits.W))
  // Level, not a pulse: the synchronous MC clock can skip host cycles.
  io.promoted.valid := localBusy && !localFromStore && !localReady && !localFallback
  io.promoted.bits := boundIndex
  val boundTick = RegInit(0.U(32.W))

  private def overlap(line: UInt, range: PrefetchWriteRange): Bool =
    line >= range.firstLine && line <= range.lastLine
  private def writeBlocked(line: UInt): Bool =
    (io.writeAccepted.valid && overlap(line, io.writeAccepted.bits)) ||
      io.activeWrites.map(w => w.valid && overlap(line, w.bits)).reduce(_ || _)

  val heldOrdinaryAr = RegInit(false.B)
  val requestLine = io.up.ar.bits.addr >> 6
  val requestIndex = requestLine(indexBits - 1, 0)
  val sameIdPending = VecInit(normalValid.zip(normalIds).map {
    case (valid, id) => valid && id === io.up.ar.bits.id
  }).asUInt.orR
  val sameLocalId = localBusy && localReq.id === io.up.ar.bits.id
  val eligible = io.up.ar.bits.addr(5, 0) === 0.U && io.up.ar.bits.len === 1.U &&
    io.up.ar.bits.size === 5.U && io.up.ar.bits.burst === 1.U
  val lineMatch = lines(requestIndex) === requestLine
  val canUseLocal = io.enable && eligible && !localBusy && !sameIdPending && !opaqueNormal && !heldOrdinaryAr && !writeBlocked(requestLine)
  completed.lookup.bits := requestLine
  completed.lookup.valid := io.up.ar.valid && canUseLocal && completed.hit && !localFallback
  completed.response.ready := localBusy && localFromStore && !localReady
  when(completed.response.fire) {
    localData := completed.response.bits
    localReady := true.B
  }
  val readyHit = canUseLocal && completed.hit
  val inflightHit = canUseLocal && state(requestIndex) === filling && lineMatch && !poison(requestIndex)
  val localHit = readyHit || inflightHit
  io.events.normalUpAr := io.up.ar.fire

  // Ordinary AR is transparent. Speculative candidates never enter or hold
  // this AXI channel. The original Baiyang read router grants them atomically
  // into an idle channel queue, without occupying its ordinary hold register.
  val retry = localBusy && localFallback
  val retrySelected = retry && !heldOrdinaryAr
  val passOrdinary = heldOrdinaryAr || (io.up.ar.valid && !sameLocalId && !localHit && !retry)
  val ordinaryWriteBusy = io.up.aw.valid || io.up.w.valid || io.writeAccepted.valid ||
    io.activeWrites.map(_.valid).reduce(_ || _)
  val ordinaryReadBusy = normalCount =/= 0.U || opaqueNormal || io.up.ar.valid || localBusy || retry
  val idleEligible = if (bankAware) {
    // Same-ID retirement may free a different slot: do not trust ranges until drain.
    val ambiguous = RegInit(false.B)
    when(normalCount === 1.U && normalRetire && !io.down.ar.fire) { ambiguous := false.B }
    when(io.down.ar.fire && (io.down.ar.bits.burst =/= 1.U ||
      normalValid.zip(normalIds).map { case (v, id) => v && id === io.down.ar.bits.id }.reduce(_ || _))) {
      ambiguous := true.B
    }
    io.enable && !io.up.ar.valid && !heldOrdinaryAr && !localBusy && !opaqueNormal &&
      !ambiguous && !ordinaryWriteBusy && io.banks.get.map(_.safe).reduce(_ || _)
  } else io.enable && !ordinaryReadBusy && !ordinaryWriteBusy && io.backendIdle
  io.events.idleEligibleCycles := idleEligible
  io.events.backendIdleCycles := io.backendIdle
  io.events.normalReadBusyCycles := ordinaryReadBusy
  io.events.normalWriteBusyCycles := ordinaryWriteBusy
  io.events.candidateLiveCycles := PopCount(state.map(_ === candidate))
  io.events.speculativeInFlightCycles := PopCount(scratchBusy)
  val candidateMask = VecInit((0 until entries).map(i =>
    state(i) === candidate && age(i) =/= 0.U && !writeBlocked(lines(i))))
  val issueIndex = PriorityEncoder(candidateMask)
  val bankPermit = WireDefault(true.B)
  val bankConflict = WireDefault(false.B)
  if (bankAware) {
    // MAP3 global cache-line bits after accounting for the channel selector.
    def key(line: UInt): UInt = Cat(line(0), line(11), line(2, 1), line(10, 9))
    def row(line: UInt): UInt = line(27, 12)
    val line = lines(issueIndex)
    val target = key(line)
    val channel = io.banks.get(line(0))
    val open = channel.open(target(4, 0))
    val hit = open.valid && open.bits === row(line)
    // Protect outstanding switches even when the hint hits the old row.
    bankConflict := (0 until normalSlots).map { i =>
      val first = normalFirstLine(i)
      normalValid(i) && (first =/= normalLastLine(i) ||
        (key(first) === target && (!hit || row(first) =/= row(line))))
    }.reduce(_ || _)
    val pending = (0 until entries).map(i => state(i) === filling && key(lines(i)) === target).reduce(_ || _)
    bankPermit := channel.safe && !bankConflict && !pending
    io.events.bankOpenHitIssue := io.speculative.fire && hit
    io.events.bankIdleMissIssue := io.speculative.fire && !hit
  }
  io.speculative.valid := idleEligible && bankPermit && candidateMask.asUInt.orR && scratchFree.asUInt.orR
  io.speculative.bits := 0.U.asTypeOf(new YuQuanAxiAddrBits)
  io.speculative.bits.id := PrefetchReadCache.InternalIdBase.U | issueIndex
  io.speculative.bits.addr := Cat(lines(issueIndex), 0.U(6.W))
  io.speculative.bits.len := 1.U
  io.speculative.bits.size := 5.U
  io.speculative.bits.burst := 1.U
  val issueSpeculative = io.speculative.fire
  val speculativeArFire = issueSpeculative
  val speculativeIndex = issueIndex
  io.events.speculativeOfferStall := io.speculative.valid && !io.speculative.ready

  io.down.ar.valid := retrySelected || passOrdinary
  io.down.ar.bits := Mux(retrySelected, localReq, io.up.ar.bits)
  when(passOrdinary && !io.down.ar.ready) { heldOrdinaryAr := true.B }
  when(passOrdinary && io.down.ar.fire) { heldOrdinaryAr := false.B }
  when(heldOrdinaryAr) { assert(io.up.ar.valid, "An offered ordinary AR cannot be withdrawn") }
  io.up.ar.ready := Mux(heldOrdinaryAr, io.down.ar.ready, !sameLocalId && !retry &&
    Mux(localHit, inflightHit || completed.lookup.ready, io.down.ar.ready))
  when(io.up.ar.fire) {
    assert(io.up.ar.bits.id < PrefetchReadCache.InternalIdBase.U,
      "Upstream AXI ID overlaps internal speculative ID space")
  }
  io.events.normalArBlockedByPrefetch := passOrdinary && io.up.ar.valid &&
    io.down.ar.ready && !io.up.ar.ready
  assert(io.events.normalArBlockedByPrefetch === 0.U,
    "Speculative management cannot delay an ordinary AR")
  when(issueSpeculative) {
    assert(idleEligible && bankPermit && !bankConflict)
    assert(!io.down.ar.valid, "Ordinary AR always wins over a speculative candidate")
  }
  val issueNormal = io.down.ar.fire
  io.events.normalDownAr := issueNormal
  when(speculativeArFire) {
    io.events.prefetchIssueToReturnCycles := 0.U
    issueTick(speculativeIndex) := cycleTick
  }
  when(issueNormal) {
    when(!opaqueNormal && normalFree.asUInt.orR) {
      normalValid(normalFreeIndex) := true.B
      normalIds(normalFreeIndex) := io.down.ar.bits.id
      val ar = io.down.ar.bits
      val bytes = (ar.len +& 1.U) << ar.size
      normalFirstLine(normalFreeIndex) := ar.addr >> 6
      // Extended addition preserves ranges ending at the top of the address space.
      normalLastLine(normalFreeIndex) := Mux(ar.burst === 0.U, ar.addr >> 6,
        (((ar.addr >> ar.size) << ar.size) +& bytes - 1.U) >> 6)
    }.otherwise { opaqueNormal := true.B }
    when(retrySelected) {
      localBusy := false.B
      localFallback := false.B
      io.events.retryBoundRead := 1.U
    }
  }
  when(issueNormal && !normalRetire) { normalCount := normalCount + 1.U }
  when(normalRetire && !issueNormal) {
    assert(normalCount =/= 0.U)
    normalCount := normalCount - 1.U
    when(normalCount === 1.U) { opaqueNormal := false.B }
  }

  val invalidated = VecInit((0 until entries).map(i =>
    io.writeAccepted.valid && state(i) =/= free && overlap(lines(i), io.writeAccepted.bits)))
  val dropCandidates = Wire(Vec(entries, Bool()))
  val superseded = VecInit((0 until entries).map(i => state(i) === candidate &&
    io.up.ar.valid && lines(i) === requestLine))
  val bankDrop = candidateMask.asUInt.orR && !bankPermit
  io.events.bankConflictDrop := bankDrop && bankConflict && idleEligible
  val busyDrop = VecInit((0 until entries).map(i => state(i) === candidate &&
    !superseded(i) && io.enable && (!idleEligible || (bankDrop && issueIndex === i.U))))
  io.events.candidateSuperseded := PopCount(superseded)
  io.events.candidateBusyDrop := PopCount(busyDrop)
  for (i <- 0 until entries) {
    dropCandidates(i) := state(i) === candidate &&
      (age(i) === 0.U || !io.enable || superseded(i) || busyDrop(i))
    when(state(i) === candidate) {
      when(age(i) =/= 0.U) { age(i) := age(i) - 1.U }
    }
    when(dropCandidates(i)) { state(i) := free }
  }

  val hintLine = io.hint.bits >> 6
  val hintIndex = hintLine(indexBits - 1, 0)
  completed.probeLine := hintLine
  val normalDuplicate = opaqueNormal || VecInit((0 until normalSlots).map(i =>
    normalValid(i) && hintLine >= normalFirstLine(i) && hintLine <= normalLastLine(i))).asUInt.orR ||
    (io.up.ar.valid && hintLine === requestLine) ||
    (localBusy && hintLine === (localReq.addr >> 6))
  val duplicate = (state(hintIndex) =/= free && lines(hintIndex) === hintLine) ||
    completed.probeHit || normalDuplicate
  val occupiedByIssue = issueSpeculative && issueIndex === hintIndex
  val occupiedByRead = io.up.ar.fire && inflightHit && requestIndex === hintIndex
  val admit = idleEligible && scratchFree.asUInt.orR && !writeBlocked(hintLine) && !duplicate && state(hintIndex) =/= filling &&
    !occupiedByIssue && !occupiedByRead
  io.events.received := io.hint.valid.asUInt
  io.events.duplicate := (io.hint.valid && duplicate).asUInt
  val rejected = io.hint.valid && !duplicate && !admit
  io.events.admissionDrop := rejected.asUInt
  when(rejected) {
    when(!io.enable) { io.events.rejectDisabled := 1.U }
      .elsewhen(ordinaryReadBusy) { io.events.rejectNormalRead := 1.U }
      .elsewhen(ordinaryWriteBusy) { io.events.rejectNormalWrite := 1.U }
      .elsewhen(!io.backendIdle) { io.events.rejectBackendBusy := 1.U }
      .elsewhen(!scratchFree.asUInt.orR) { io.events.rejectNoCredit := 1.U }
      .otherwise { io.events.rejectConflict := 1.U }
  }
  assert(io.events.received === io.events.admitted +& io.events.duplicate +& io.events.admissionDrop)
  assert(io.events.admissionDrop === io.events.rejectDisabled +& io.events.rejectNormalRead +&
    io.events.rejectNormalWrite +& io.events.rejectBackendBusy +& io.events.rejectNoCredit +&
    io.events.rejectConflict)
  val installCandidate = io.hint.valid && admit
  val replacedCandidates = VecInit((0 until entries).map(i =>
    installCandidate && hintIndex === i.U && state(i) === candidate))
  io.events.candidateDropped := PopCount(VecInit((0 until entries).map(i =>
    dropCandidates(i) || replacedCandidates(i))))
  when(installCandidate) {
    io.events.admitted := 1.U
    state(hintIndex) := candidate
    lines(hintIndex) := hintLine
    poison(hintIndex) := false.B
    error(hintIndex) := false.B
    age(hintIndex) := lifetime.U
    candidateTick(hintIndex) := cycleTick
  }
  when(issueSpeculative) {
    state(issueIndex) := filling
    scratchBusy(allocScratch) := true.B
    scratchSlot(issueIndex) := allocScratch
    poison(issueIndex) := false.B
    error(issueIndex) := false.B
    fillBeat(issueIndex) := false.B
    io.events.issueIndex := issueIndex
    io.events.issued := 1.U
  }
  when(io.up.ar.fire && localHit) {
    localBusy := true.B
    localReady := false.B
    localFromStore := readyHit
    localFallback := false.B
    localReq := io.up.ar.bits
    localBeat := false.B
    boundIndex := requestIndex
    when(!readyHit) { boundTick := cycleTick }
    when(readyHit) {
      io.events.readyHitLeadMcCycles := completed.hitAge
      io.events.readyHit := 1.U
    }.otherwise {
      io.events.inflightBind := 1.U
      io.events.bindIndex := requestIndex
      val lead = cycleTick - issueTick(requestIndex)
      io.events.inflightBindLeadCycles := lead
      io.events.bindLead0To4 := lead >= 0.U && lead <= 4.U
      io.events.bindLead5To8 := lead >= 5.U && lead <= 8.U
      io.events.bindLead9To16 := lead >= 9.U && lead <= 16.U
      io.events.bindLead17To32 := lead >= 17.U && lead <= 32.U
      io.events.bindLead33To64 := lead >= 33.U && lead <= 64.U
      io.events.bindLead65To128 := lead >= 65.U && lead <= 128.U
      io.events.bindLead129To256 := lead >= 129.U && lead <= 256.U
      io.events.bindLeadOver256 := lead >= 257.U
    }
  }

  // Backend R has no added queue. Lock only the selected source under
  // backpressure, preserving AXI stability without registering normal data.
  val speculativeReturn = io.down.r.bits.id >= PrefetchReadCache.InternalIdBase.U
  val backendValid = io.down.r.valid && !speculativeReturn
  val localValid = localBusy && localReady
  val responseHeld = RegInit(false.B)
  val heldLocal = RegInit(false.B)
  val preferLocal = RegInit(false.B)
  val selectLocal = Mux(responseHeld, heldLocal, localValid && (!backendValid || preferLocal))
  val localResponse = WireDefault(0.U.asTypeOf(new YuQuanAxiRBits))
  localResponse.id := localReq.id
  localResponse.data := Mux(localBeat, localData(511, 256), localData(255, 0))
  localResponse.last := localBeat
  io.up.r.valid := Mux(selectLocal, localValid, backendValid)
  io.up.r.bits := Mux(selectLocal, localResponse, io.down.r.bits)
  io.down.r.ready := Mux(speculativeReturn, true.B, !selectLocal && io.up.r.ready)
  io.events.normalRBlockedByLocal := backendValid && selectLocal && io.up.r.ready
  when(io.up.r.valid && !io.up.r.ready) {
    responseHeld := true.B
    heldLocal := selectLocal
  }
  when(io.up.r.fire) {
    responseHeld := false.B
    preferLocal := !selectLocal
    when(selectLocal) {
      when(localBeat) { localBusy := false.B; localReady := false.B }
        .otherwise { localBeat := true.B }
    }
  }
  val returnIndex = io.down.r.bits.id(indexBits - 1, 0)
  val returnScratch = if (maxInFlight == 1) 0.U(0.W) else scratchSlot(returnIndex)
  val returnMatches = VecInit(normalValid.zip(normalIds).map {
    case (valid, id) => valid && id === io.down.r.bits.id
  })
  when(io.down.r.fire && !speculativeReturn) {
    assert(returnMatches.asUInt.orR || opaqueNormal, "Normal R has no accepted read")
    when(io.down.r.bits.last) {
      normalRetire := true.B
      when(returnMatches.asUInt.orR) { normalValid(PriorityEncoder(returnMatches)) := false.B }
    }
  }
  when(io.down.r.fire && speculativeReturn) {
    assert(state(returnIndex) === filling, "Speculative R has no live internal token")
    assert(io.down.r.bits.id === (PrefetchReadCache.InternalIdBase.U | returnIndex))
    assert(io.down.r.bits.last === fillBeat(returnIndex), "Speculative R burst must contain exactly two beats")
    when(!io.down.r.bits.last) { scratchData(returnScratch) := io.down.r.bits.data }
    error(returnIndex) := error(returnIndex) || io.down.r.bits.resp =/= 0.U
    fillBeat(returnIndex) := true.B
    when(io.down.r.bits.last) {
      state(returnIndex) := free
      scratchBusy(returnScratch) := false.B
      val returnedLine = Cat(io.down.r.bits.data, scratchData(returnScratch))
      io.events.prefetchIssueToReturnCycles := cycleTick - issueTick(returnIndex)
      io.events.prefetchReturnSample := 1.U
      val unusable = poison(returnIndex) || error(returnIndex) || io.down.r.bits.resp =/= 0.U ||
        writeBlocked(lines(returnIndex)) || !io.enable
      val bound = localBusy && !localFromStore && !localReady && !localFallback && boundIndex === returnIndex
      // A demand binding in the same cycle as the last beat must not be lost.
      // Inflight acceptance is independent of the completion SRAM port.
      val justBound = io.up.ar.valid && inflightHit && !sameLocalId && !retry && requestIndex === returnIndex
      when(bound || justBound) {
        when(unusable) {
          localFallback := true.B
          localReady := false.B
        }.otherwise {
          localData := returnedLine
          localReady := true.B
          io.events.boundWaitCycles := Mux(justBound, 0.U, cycleTick - boundTick)
          io.events.boundWaitSample := 1.U
        }
      }.elsewhen(unusable) {
        io.events.discardedOnReturn := 1.U
      }.otherwise {
        completed.fill.valid := true.B
        completed.fill.bits.line := lines(returnIndex)
        completed.fill.bits.data := returnedLine
        when(!completed.fill.ready) { io.events.discardedOnReturn := 1.U }
      }
    }
  }

  // Admission already excludes writes to the new line, so a new tag wins
  // invalidation of the old tag. Issued tokens survive write/disable poisoning.
  for (i <- 0 until entries) {
    when(state(i) === filling) {
      when(invalidated(i) || !io.enable) { poison(i) := true.B }
    }.elsewhen(invalidated(i) && !(installCandidate && hintIndex === i.U)) {
      state(i) := free
    }
  }
  io.events.writeInvalidated := PopCount(invalidated) +& completed.invalidated
}
