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
import OpenMc.NativeCachePrefetchPort

/** AXI ingress owned by the controller, before dual-channel address splitting. */
class YuQuanPrefetchController(
  entries: Int = 256,
  maxInFlight: Int = 8,
  normalSlots: Int = 64,
  writeSlots: Int = 512,
  cacheEntries: Int = 4096,
  cacheWays: Int = 4,
  externalNativeStore: Boolean = false,
  bankAware: Boolean = false
) extends Module {
  val io = IO(new Bundle {
    val enable = Input(Bool())
    val promoted = Output(Valid(UInt(8.W)))
    val banks = Option.when(bankAware)(Input(Vec(2, new PrefetchBankView)))
    val backendIdle = Input(Bool())
    val speculative = Decoupled(new YuQuanAxiAddrBits)
    val up = new YuQuanAxiIO
    val down = Flipped(new YuQuanAxiIO)
    val events = Output(new PrefetchEvents)
    val nativeStore = Option.when(externalNativeStore)(Flipped(new NativeCachePrefetchPort))
  })
  private val preciseWriteRanges = writeSlots.min(32)
  private val writeRangeSlots = preciseWriteRanges + (if (writeSlots > preciseWriteRanges) 1 else 0)
  val ingress = Module(new PrefetchWriteIngress(writeSlots, preciseWriteRanges))
  val reads = Module(new PrefetchReadCache(entries, maxInFlight, normalSlots, writeRangeSlots,
    cacheEntries = cacheEntries, cacheWays = cacheWays, externalNativeStore = externalNativeStore, bankAware = bankAware))
  io.promoted := reads.io.promoted
  if (bankAware) reads.io.banks.get := io.banks.get
  io.nativeStore.zip(reads.io.nativeStore).foreach { case (out, in) => out <> in }
  ingress.io.up <> io.up
  reads.io.up <> ingress.io.down
  io.down <> reads.io.down
  reads.io.enable := io.enable
  reads.io.backendIdle := io.backendIdle
  io.speculative <> reads.io.speculative
  reads.io.hint := ingress.io.hint
  reads.io.writeAccepted := ingress.io.writeAccepted
  reads.io.activeWrites := ingress.io.activeWrites
  io.events := reads.io.events
  val service = Module(new ReadServiceObserver(normalSlots))
  service.io.start.valid := io.up.ar.fire
  service.io.start.bits := io.up.ar.bits.id
  service.io.response.valid := io.up.r.fire
  service.io.response.bits.id := io.up.r.bits.id
  service.io.response.bits.last := io.up.r.bits.last
  io.events.readFirstLatencyCycles := service.io.events.firstCycles
  io.events.readFirstLatencySamples := service.io.events.firstSamples
  io.events.readLastLatencyCycles := service.io.events.lastCycles
  io.events.readLastLatencySamples := service.io.events.lastSamples
  io.events.readLatencyTrackingDropped := service.io.events.trackingDropped
  io.events.readLatencyUntrackedBeats := service.io.events.untrackedBeats
  io.events.readLatencyUntrackedLast := service.io.events.untrackedLast
  io.events.readLatencyUnsafeCycles := service.io.events.unsafeCycles
}
