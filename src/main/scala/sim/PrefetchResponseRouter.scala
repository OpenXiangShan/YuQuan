/***************************************************************************************
 * Copyright (c) 2026 Beijing Institute of Open Source Chip (BOSC)
 * Copyright (c) 2026 Institute of Computing Technology, Chinese Academy of Sciences (ICT, CAS)
 * YuQuan is licensed under Mulan PSL v2.
 * You may obtain a copy at http://license.coscl.org.cn/MulanPSL2
 ***************************************************************************************/
package OpenMc.sim

import chisel3._
import chisel3.util._

/** Preserve original normal-response route ordering, but drain private-ID
  * speculative returns without allocating or waiting on that route FIFO.
  * Ready normal data wins over speculation. No added response pipeline stage.
  */
class PrefetchResponseRouter extends Module {
  val io = IO(new Bundle {
    val channel = Vec(2, Flipped(Decoupled(new YuQuanAxiRBits)))
    val route = Flipped(Decoupled(Bool()))
    val out = Decoupled(new YuQuanAxiRBits)
  })
  val speculative = VecInit(io.channel.map(r =>
    r.valid && r.bits.id >= PrefetchReadCache.InternalIdBase.U))
  val normalChannel = io.route.bits.asUInt
  val normalValid = io.route.valid && io.channel(normalChannel).valid && !speculative(normalChannel)
  val held = RegInit(false.B)
  val heldChannel = RegInit(false.B)
  val selected = Mux(held, heldChannel.asUInt,
    Mux(normalValid, normalChannel, PriorityEncoder(speculative)))
  io.out.valid := Mux(held, io.channel(heldChannel.asUInt).valid, normalValid || speculative.asUInt.orR)
  io.out.bits := io.channel(selected).bits
  val isSpeculative = io.out.bits.id >= PrefetchReadCache.InternalIdBase.U
  io.route.ready := io.out.fire && !isSpeculative && io.out.bits.last
  for (ch <- 0 until 2) {
    io.channel(ch).ready := io.out.ready && io.out.valid && selected === ch.U
  }
  when(io.out.valid && !io.out.ready) {
    held := true.B
    heldChannel := selected.asBool
  }
  when(io.out.fire) { held := false.B }
  when(io.out.valid && !isSpeculative) {
    assert(io.route.valid && selected === normalChannel,
      "Ordinary response must retain its original Baiyang route order")
  }
}
