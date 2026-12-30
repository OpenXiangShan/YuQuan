/***************************************************************************************
 * Copyright (c) 2026 Beijing Institute of Open Source Chip (BOSC)
 * Copyright (c) 2026 Institute of Computing Technology, Chinese Academy of Sciences (ICT, CAS)
 * YuQuan is licensed under Mulan PSL v2.
 * You may obtain a copy at http://license.coscl.org.cn/MulanPSL2
 ***************************************************************************************/
package OpenMc.sim

import chisel3._
import chisel3.util._
import OpenMc.AXI_PARAM

/** Original Baiyang normal-AR hold and routing, with a disposable side input.
  * Speculation bypasses the ordinary hold and is granted only atomically with
  * both channel and response-route space. It can never leave a stalled AXI offer.
  * The channel inputs must be non-flow, non-pipe queues (READY independent of VALID).
  */
class PrefetchReadRouter extends Module {
  val io = IO(new Bundle {
    val normal = Flipped(Decoupled(new YuQuanAxiAddrBits))
    val speculative = Flipped(Decoupled(new YuQuanAxiAddrBits))
    val channel = Vec(2, Decoupled(new YuQuanAxiAddrBits))
    val route = Decoupled(Bool())
    val ordinaryEmpty = Output(Bool())
  })
  val hold = Module(new Queue(new YuQuanAxiAddrBits, 1, pipe = false, flow = false))
  hold.io.enq <> io.normal
  val normalSel = hold.io.deq.bits.addr(6)
  val normalReady = VecInit(io.channel.map(_.ready))(normalSel) && io.route.ready
  val normalFire = hold.io.deq.valid && normalReady
  hold.io.deq.ready := normalReady
  io.ordinaryEmpty := !hold.io.deq.valid && !io.normal.valid

  val specSel = io.speculative.bits.addr(6)
  io.speculative.ready := io.ordinaryEmpty && io.route.ready && VecInit(io.channel.map(_.ready))(specSel)
  val specFire = io.speculative.fire
  val selected = Mux(specFire, io.speculative.bits, hold.io.deq.bits)
  val sel = Mux(specFire, specSel, normalSel)
  // Speculation owns private IDs, not ordinary response-order entries.
  io.route.valid := normalFire
  io.route.bits := sel
  for (ch <- 0 until 2) {
    io.channel(ch).valid := (normalFire || specFire) && sel === ch.U
    io.channel(ch).bits := selected
    io.channel(ch).bits.addr := Cat(0.U(1.W), selected.addr(AXI_PARAM.AXI_ADDRW - 1, 7), selected.addr(5, 0))
    when(specFire) {
      assert(!hold.io.deq.valid && !io.normal.valid)
      assert(io.route.ready)
    }
    when(io.channel(ch).valid) { assert(io.channel(ch).ready) }
  }
}
