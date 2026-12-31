/***************************************************************************************
* Copyright (c) 2026 Beijing Institute of Open Source Chip (BOSC)
* Copyright (c) 2026 Institute of Computing Technology, Chinese Academy of Sciences (ICT, CAS)
*
* YuQuan is licensed under Mulan PSL v2.
* You can use this software according to the terms and conditions of the Mulan PSL v2.
* You may obtain a copy of Mulan PSL v2 at:
*          http://license.coscl.org.cn/MulanPSL2
*
* THIS SOFTWARE IS PROVIDED ON AN "AS IS" BASIS, WITHOUT WARRANTIES OF ANY KIND,
* EITHER EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO NON-INFRINGEMENT,
* MERCHANTABILITY OR FIT FOR A PARTICULAR PURPOSE.
*
* See the Mulan PSL v2 for more details.
***************************************************************************************/
package OpenMc.sim

import chisel3._
import chisel3.util._
import OpenMc._

/** Shared AXI4 address-channel payload used by both AW and AR. */
class YuQuanAxiAddrBits extends Bundle {
  val id    = UInt(AXI_PARAM.AXI_IDW.W)
  val addr  = UInt(AXI_PARAM.AXI_ADDRW.W)
  val len   = UInt(AXI_PARAM.AXI_LENW.W)
  val size  = UInt(AXI_PARAM.AXI_SIZEW.W)
  val burst = UInt(AXI_PARAM.AXI_BURSTW.W)
  val user  = UInt(AXI_PARAM.AXI_USERW.W)
  val qos   = UInt(AXI_PARAM.AXI_QOSW.W)
}

class YuQuanAxiWBits extends Bundle {
  val user = UInt(AXI_PARAM.AXI_USERW.W)
  val data = UInt(AXI_PARAM.AXI_DATAW.W)
  val strb = UInt(AXI_PARAM.AXI_STRBW.W)
  val last = Bool()
}

class YuQuanAxiBBits extends Bundle {
  val id   = UInt(AXI_PARAM.AXI_IDW.W)
  val resp = UInt(AXI_PARAM.AXI_RESPW.W)
  val user = UInt(AXI_PARAM.AXI_USERW.W)
}

class YuQuanAxiRBits extends Bundle {
  val id   = UInt(AXI_PARAM.AXI_IDW.W)
  val user = UInt(AXI_PARAM.AXI_USERW.W)
  val data = UInt(AXI_PARAM.AXI_DATAW.W)
  val resp = UInt(AXI_PARAM.AXI_RESPW.W)
  val last = Bool()
}

class YuQuanAxiIO extends Bundle {
  val aw = Flipped(Decoupled(new YuQuanAxiAddrBits))
  val w  = Flipped(Decoupled(new YuQuanAxiWBits))
  val b  = Decoupled(new YuQuanAxiBBits)
  val ar = Flipped(Decoupled(new YuQuanAxiAddrBits))
  val r  = Decoupled(new YuQuanAxiRBits)
}

/** 256-bit DFI beat split into four 64-bit scalar fields (GSIM ExtModule compatible). */
class YuQuanDfiData256 extends Bundle {
  val w0 = UInt(64.W)
  val w1 = UInt(64.W)
  val w2 = UInt(64.W)
  val w3 = UInt(64.W)

  def asUInt256: UInt = Cat(w3, w2, w1, w0)
}

object YuQuanDfiData256 {
  def fromUInt(v: UInt): YuQuanDfiData256 = {
    val d = Wire(new YuQuanDfiData256)
    d.w0 := v(63, 0)
    d.w1 := v(127, 64)
    d.w2 := v(191, 128)
    d.w3 := v(255, 192)
    d
  }
}

/** MC -> DFI C++ model payload (sampled on mcClk when mcClkEn is asserted). */
class YuQuanDfiReqIO extends Bundle {
  val frequency  = UInt(32.W)
  val ctrlupdReq = UInt(32.W)
  val lpReq      = UInt(32.W)
  val cmdValid   = UInt(32.W)
  val cmdKind    = UInt(32.W)
  val cmdRank    = UInt(32.W)
  val cmdBank    = UInt(32.W)
  val cmdArg0    = UInt(64.W)
  val cmdArg1    = UInt(64.W)
  val rddataEn   = UInt(32.W)
  val wrdataEn   = UInt(32.W)
  val wrdataMask = UInt(32.W)
  val wrdata     = new YuQuanDfiData256
}

/** DFI C++ model -> MC response payload (1-MC-cycle registered outputs from host wrapper). */
class YuQuanDfiRespIO extends Bundle {
  val rddata      = new YuQuanDfiData256
  val rddataValid = UInt(16.W)
  val rddataDbiN  = UInt(32.W)
  val ctrlupdAck  = Bool()
  val lpAck       = Bool()
}

class YuQuanDfiHostIO extends Bundle {
  val req  = Output(new YuQuanDfiReqIO)
  val resp = Input(new YuQuanDfiRespIO)
}

private case class ApbInitStep(addr: Int, data: Long, isPoll: Boolean = false, mask: Long = 0xffffffffL)

private case class DecodedDfiPhase(valid: Bool, kind: UInt, rank: UInt, bank: UInt, arg0: UInt, arg1: UInt)

private class YuQuanApbCtrlIO extends Bundle {
  val paddr   = UInt(12.W)
  val pwdata  = UInt(32.W)
  val pwrite  = Bool()
  val psel    = Bool()
  val penable = Bool()
}

/** Broadcast APB3 auto-initializer driving all memory channels in the mcClk domain. */
private class YuQuanApbInit extends Module {
  val io = IO(new Bundle {
    val ctrl   = Output(new YuQuanApbCtrlIO)
    val pready = Input(Bool())
    val prdata = Input(UInt(32.W))
    val isPoll = Output(Bool())
    val done   = Output(Bool())
  })

  // DDR4-3200 timing and SCG/Filter/AddrMap initialization (see APB/Reg.scala)
  private val initSeq: Seq[ApbInitStep] = Seq(
    ApbInitStep(0x000, 0x10822516L), // scg.tmchk0
    ApbInitStep(0x004, 0x0408040cL), // scg.tmchk1
    ApbInitStep(0x008, 0x0a180c34L), // scg.tmchk2
    ApbInitStep(0x014, 0x04000105L), // scg.dfi0
    ApbInitStep(0x028, 0x00141008L), // scg.tmchk3
    ApbInitStep(0x01c, 0x00000001L), // scg.dfi3
    ApbInitStep(0x010, 0x00015e80L), // scg.ref2
    ApbInitStep(0x100, 0x00000000L), // filter.ctrl (bypass cache)
    ApbInitStep(0x060, 0x0a0a0c0aL), // scg.raparam
    ApbInitStep(0x040, 0x000d0145L), // scg.initmparam0
    ApbInitStep(0x044, 0x00005018L), // scg.initmparam1
    ApbInitStep(0x048, 0x00008400L), // scg.initmparam2
    ApbInitStep(0x04c, 0x00010044L), // scg.mrsmode0
    ApbInitStep(0x050, 0x00000028L), // scg.mrsmode1
    ApbInitStep(0x054, 0x00400000L), // scg.mrsmode2
    ApbInitStep(0x058, 0x00001000L), // scg.mrsmode3
    ApbInitStep(0x300, 0x00000003L), // addrmap (MAP3 dual-rank)
    ApbInitStep(0x02c, 0x00001e78L), // scg.ref1
    ApbInitStep(0x064, 0x00000001L), // scg.mode
    ApbInitStep(0x020, 0x0000008cL), // scg.clspg
    ApbInitStep(0xff4, 0x00000001L), // apbcfg (apbDone = 1)
    ApbInitStep(0x03c, 0x00000001L, isPoll = true, mask = 0x00000001L), // poll scg.ddrstat
    ApbInitStep(0x034, 0x00000001L)  // scg.mcctrl (gen = 1)
  )

  private val sIdle :: sSetup :: sAccess :: sDone :: Nil = Enum(4)
  private val state = RegInit(sIdle)
  private val idx   = RegInit(0.U(log2Ceil(initSeq.length).W))
  private val done  = RegInit(false.B)

  private val curIsPoll = VecInit(initSeq.map(_.isPoll.B))(idx)
  private val curAddr   = VecInit(initSeq.map(_.addr.U(12.W)))(idx)
  private val curData   = VecInit(initSeq.map(_.data.U(32.W)))(idx)
  private val curMask   = VecInit(initSeq.map(_.mask.U(32.W)))(idx)

  io.ctrl.paddr   := curAddr
  io.ctrl.pwdata  := curData
  io.ctrl.pwrite  := !curIsPoll
  io.ctrl.psel    := state === sSetup || state === sAccess
  io.ctrl.penable := state === sAccess
  io.isPoll       := curIsPoll
  io.done         := done

  switch(state) {
    is(sIdle)   { when(!done) { state := sSetup } }
    is(sSetup)  { state := sAccess }
    is(sAccess) {
      when(io.pready) {
        when(!curIsPoll || ((io.prdata & curMask) === curData)) {
          when(idx === (initSeq.length - 1).U) {
            done  := true.B
            state := sDone
          }.otherwise {
            idx   := idx + 1.U
            state := sSetup
          }
        }.otherwise {
          state := sSetup
        }
      }
    }
    is(sDone)   { state := sDone }
  }
}

/** Single-channel mc_top wrapper: synchronous clock-enable AXI bridge + 2-phase DFI decoder. */
private class YuQuanChannelBridge(bridgeFifoDepth: Int, wOrderCountW: Int) extends Module {
  val io = IO(new Bundle {
    val axi       = new YuQuanAxiIO
    val mcClk     = Input(Clock())
    val channelPerf = Output(new ChannelPerfSample)
    val mcClkEn   = Input(Bool())
    val apbCtrl   = Input(new YuQuanApbCtrlIO)
    val apbPready = Output(Bool())
    val apbPrdata = Output(UInt(32.W))
    val bankPolicy = Input(Bool())
    val promoted = Flipped(Valid(UInt(8.W)))
    val bankEvents = Output(Vec(32, new OpenMc.sim.BankIssueEvents))
    val bankView = Output(new OpenMc.sim.PrefetchBankView)
    val prefetchIdle = Output(Bool())
    val prefetchIdleUnsafe = Output(Bool())
    val prefetchStore = new NativeCachePrefetchPort
    val dfi       = new YuQuanDfiHostIO
  })

  private val dfiFreqPoint = 5.U(32.W)
  // DFI command kind encoding shared with simulation/src/dfi/dfi_dpi_helper.cpp.
  private val (cmdNop, cmdActive, cmdRead, cmdWrite, cmdPrecharge, cmdRefresh, cmdMrs, cmdZq, cmdUnknown) =
    (0.U(4.W), 1.U(4.W), 2.U(4.W), 3.U(4.W), 4.U(4.W), 5.U(4.W), 6.U(4.W), 7.U(4.W), 8.U(4.W))

  private val mcReset = reset.asAsyncReset
  private val mc      = Module(new mc_top)
  mc.io.bankPolicy := io.bankPolicy
  mc.io.promoted := io.promoted
  io.bankEvents := mc.io.bankEvents
  mc.io.clk          := io.mcClk
  mc.io.rst          := mcReset
  mc.io.mig_phy_done := true.B
  val nativePrefetchClock = Module(new NativePrefetchClockBridge)
  nativePrefetchClock.io.tick := io.mcClkEn
  nativePrefetchClock.io.up <> io.prefetchStore
  nativePrefetchClock.io.down <> mc.io.prefetchStore
  mc.io.apb.pclk     := io.mcClk
  mc.io.apb.presetn  := !reset.asBool
  mc.io.apb.paddr    := io.apbCtrl.paddr
  mc.io.apb.pwdata   := io.apbCtrl.pwdata
  mc.io.apb.pwrite   := io.apbCtrl.pwrite
  mc.io.apb.psel     := io.apbCtrl.psel
  mc.io.apb.penable  := io.apbCtrl.penable
  io.apbPready       := mc.io.apb.pready
  io.apbPrdata       := mc.io.apb.prdata

  // 1. Synchronous clock-enable AXI crossing queues (CPU clock <-> mcClk)
  private def q[T <: Data](gen: T): Queue[T] =
    Module(new Queue(gen, bridgeFifoDepth, pipe = false, flow = false))

  private val (awQ, wQ, bQ, arQ, rQ) = (
    q(new YuQuanAxiAddrBits),
    q(new YuQuanAxiWBits),
    q(new YuQuanAxiBBits),
    q(new YuQuanAxiAddrBits),
    q(new YuQuanAxiRBits)
  )
  awQ.io.enq <> io.axi.aw
  wQ.io.enq  <> io.axi.w
  io.axi.b   <> bQ.io.deq
  arQ.io.enq <> io.axi.ar
  io.axi.r   <> rQ.io.deq

  io.bankView.open := mc.io.bankView.open
  io.bankView.safe := mc.io.bankView.safe && !awQ.io.deq.valid && !wQ.io.deq.valid &&
    !bQ.io.deq.valid && !arQ.io.deq.valid && !rQ.io.deq.valid
  io.prefetchIdleUnsafe := mc.io.prefetchIdleUnsafe

  // Include all root-domain bridge queues: a gap at AXI ingress is not idle.
  io.prefetchIdle := mc.io.prefetchIdle && !awQ.io.deq.valid && !wQ.io.deq.valid &&
    !bQ.io.deq.valid && !arQ.io.deq.valid && !rQ.io.deq.valid

  io.channelPerf := mc.io.channelPerf
  io.channelPerf.idle := mc.io.channelPerf.idle && !awQ.io.deq.valid && !wQ.io.deq.valid &&
    !bQ.io.deq.valid && !arQ.io.deq.valid && !rQ.io.deq.valid

  // Registered AW-before-W ordering counter in mcClk domain (avoids combinational awready -> wvalid)
  private val wAllowed = Wire(Bool())
  private val mcAwFire = awQ.io.deq.valid && mc.io.awio.awready
  private val mcWFire  = wQ.io.deq.valid && wAllowed && mc.io.wio.wready
  withClockAndReset(io.mcClk, mcReset) {
    val wOrderCount = RegInit(0.U(wOrderCountW.W))
    wAllowed    := wOrderCount =/= 0.U
    wOrderCount := wOrderCount + mcAwFire.asUInt - (mcWFire && wQ.io.deq.bits.last).asUInt
  }

  // Flat AXI_*{AW,W,B,AR,R}IO <-> Decoupled bridge queues
  mc.io.awio.awid    := awQ.io.deq.bits.id
  mc.io.awio.awaddr  := awQ.io.deq.bits.addr
  mc.io.awio.awlen   := awQ.io.deq.bits.len
  mc.io.awio.awsize  := awQ.io.deq.bits.size
  mc.io.awio.awburst := awQ.io.deq.bits.burst
  mc.io.awio.awuser  := awQ.io.deq.bits.user
  mc.io.awio.awqos   := awQ.io.deq.bits.qos
  mc.io.awio.awvalid := awQ.io.deq.valid
  awQ.io.deq.ready   := mc.io.awio.awready && io.mcClkEn

  mc.io.wio.wuser  := wQ.io.deq.bits.user
  mc.io.wio.wdata  := wQ.io.deq.bits.data
  mc.io.wio.wstrb  := wQ.io.deq.bits.strb
  mc.io.wio.wlast  := wQ.io.deq.bits.last
  mc.io.wio.wvalid := wQ.io.deq.valid && wAllowed
  wQ.io.deq.ready  := mc.io.wio.wready && wAllowed && io.mcClkEn

  bQ.io.enq.valid     := mc.io.bio.bvalid && io.mcClkEn
  bQ.io.enq.bits.id   := mc.io.bio.bid
  bQ.io.enq.bits.resp := mc.io.bio.bresp
  bQ.io.enq.bits.user := mc.io.bio.buser
  mc.io.bio.bready    := bQ.io.enq.ready

  mc.io.ario.arid    := arQ.io.deq.bits.id
  mc.io.ario.araddr  := arQ.io.deq.bits.addr
  mc.io.ario.arlen   := arQ.io.deq.bits.len
  mc.io.ario.arsize  := arQ.io.deq.bits.size
  mc.io.ario.arburst := arQ.io.deq.bits.burst
  mc.io.ario.aruser  := arQ.io.deq.bits.user
  mc.io.ario.arqos   := arQ.io.deq.bits.qos
  mc.io.ario.arvalid := arQ.io.deq.valid
  arQ.io.deq.ready   := mc.io.ario.arready && io.mcClkEn

  rQ.io.enq.valid     := mc.io.rio.rvalid && io.mcClkEn
  rQ.io.enq.bits.id   := mc.io.rio.rid
  rQ.io.enq.bits.user := mc.io.rio.ruser
  rQ.io.enq.bits.data := mc.io.rio.rdata
  rQ.io.enq.bits.resp := mc.io.rio.rresp
  rQ.io.enq.bits.last := mc.io.rio.rlast
  mc.io.rio.rready    := rQ.io.enq.ready

  // 2. DFI static PHY/training tie-offs and 2-phase command decoding
  private def decodeDfiPhase(dfictrl: dfiCtl, phase: Int): DecodedDfiPhase = {
    val actN = dfictrl.dfi_act_n(phase)
    val csN  = dfictrl.dfi_cs_n(phase)
    val bank = dfictrl.dfi_bank(phase)
    val bg   = dfictrl.dfi_bg(phase)
    val addr = dfictrl.dfi_address(phase)

    val kind = Mux(
      !actN,
      cmdActive,
      MuxLookup(Cat(actN, dfictrl.dfi_ras_n(phase), dfictrl.dfi_cas_n(phase), dfictrl.dfi_we_n(phase)), cmdUnknown)(
        Seq(
          "b1111".U -> cmdNop,
          "b1101".U -> cmdRead,
          "b1100".U -> cmdWrite,
          "b1010".U -> cmdPrecharge,
          "b1001".U -> cmdRefresh,
          "b1000".U -> cmdMrs,
          "b1110".U -> cmdZq
        )
      )
    )

    val valid     = (!csN(0) || !csN(1)) && kind =/= cmdNop && kind =/= cmdUnknown
    // YuQuan column encoding: col[0] = addr[2], col[9:3] = addr[9:3]
    val yuquanCol = Cat(0.U(22.W), addr(9, 3), 0.U(2.W), addr(2))
    val arg0 = MuxLookup(kind, 0.U(32.W))(Seq(
      cmdActive    -> Cat(0.U((32 - BUNDLE_PARAM.ABITS).W), addr),
      cmdRead      -> yuquanCol,
      cmdWrite     -> yuquanCol,
      cmdPrecharge -> Cat(0.U(31.W), addr(10)),
      cmdMrs       -> Cat(0.U(29.W), bg(0), bank(1, 0))
    ))
    val arg1 = Mux(kind === cmdMrs, Cat(0.U(18.W), addr(13, 0)), 0.U(32.W))

    DecodedDfiPhase(
      valid = valid,
      kind  = Mux(valid, kind, 0.U(4.W)),
      rank  = Mux(valid, Mux(!csN(0), 0.U(2.W), 1.U(2.W)), 0.U(2.W)),
      bank  = Mux(valid, Cat(bg(1, 0), bank(1, 0)), 0.U(4.W)),
      arg0  = Mux(valid, arg0, 0.U(32.W)),
      arg1  = Mux(valid, arg1, 0.U(32.W))
    )
  }

  private val mcDfi = mc.io.dfi
  mcDfi.dfiupdate.dfi_phyupd_req            := false.B
  mcDfi.dfiupdate.dfi_phyupd_type           := 0.U
  mcDfi.dfistatus.dfi_init_complete         := true.B
  mcDfi.dfistatus.dfi_alert_n               := "b11".U
  mcDfi.dfitraining.dfi_rdlvl_req           := false.B
  mcDfi.dfitraining.dfi_phy_rdlvl_cs_n      := "b11".U
  mcDfi.dfitraining.dfi_rdlvl_resp          := 0.U
  mcDfi.dfitraining.dfi_rdlvl_gate_req      := false.B
  mcDfi.dfitraining.dfi_phy_rdlvl_gate_cs_n := "b11".U
  mcDfi.dfitraining.dfi_wrlvl_req           := 0.U
  mcDfi.dfitraining.dfi_phy_wrlvl_cs_n      := "b11".U
  mcDfi.dfitraining.dfi_wrlvl_resp          := 0.U
  mcDfi.dfitraining.dfi_phylvl_req_cs_n     := true.B

  mcDfi.dfirddata.dfi_rddata       := io.dfi.resp.rddata.asUInt256
  mcDfi.dfirddata.dfi_rddata_valid := io.dfi.resp.rddataValid
  mcDfi.dfirddata.dfi_rddata_dbi_n := io.dfi.resp.rddataDbiN
  mcDfi.dfiupdate.dfi_ctrlupd_ack  := io.dfi.resp.ctrlupdAck
  mcDfi.dfilp.dfi_lp_ack           := io.dfi.resp.lpAck

  private val (p0, p1) = (decodeDfiPhase(mcDfi.dfictrl, 0), decodeDfiPhase(mcDfi.dfictrl, 1))
  io.dfi.req.frequency  := dfiFreqPoint
  io.dfi.req.ctrlupdReq := Cat(0.U(31.W), mcDfi.dfiupdate.dfi_ctrlupd_req)
  io.dfi.req.lpReq      := Cat(0.U(30.W), mcDfi.dfilp.dfi_lp_data_req, mcDfi.dfilp.dfi_lp_ctrl_req)
  io.dfi.req.cmdValid   := Cat(0.U(30.W), p1.valid, p0.valid)
  io.dfi.req.cmdKind    := Cat(0.U(24.W), p1.kind, p0.kind)
  io.dfi.req.cmdRank    := Cat(0.U(28.W), p1.rank, p0.rank)
  io.dfi.req.cmdBank    := Cat(0.U(24.W), p1.bank, p0.bank)
  io.dfi.req.cmdArg0    := Cat(p1.arg0, p0.arg0)
  io.dfi.req.cmdArg1    := Cat(p1.arg1, p0.arg1)
  io.dfi.req.rddataEn   := Cat(0.U((32 - BUNDLE_PARAM.RdDataEnWidth).W), mcDfi.dfirddata.dfi_rddata_en)
  io.dfi.req.wrdataEn   := Cat(0.U((32 - BUNDLE_PARAM.WrDataEnWidth).W), mcDfi.dfiwrdata.dfi_wrdata_en)
  io.dfi.req.wrdataMask := mcDfi.dfiwrdata.dfi_wdata_mask
  io.dfi.req.wrdata     := YuQuanDfiData256.fromUInt(mcDfi.dfiwrdata.dfi_wdata)
}

/**
 * Dual-channel YuQuan DDR4 memory controller simulation wrapper in pure Chisel.
 *
 * Host wrappers (e.g. XiangShan's AXI4YuQuanDDR) connect `mcClk` via a clock-gate
 * driven by `mcClkEn` and `clock`, and bind `dfi(0..1)` to the C++ DFI model.
 * Using a synchronous clock-enable (`mcClkEn`) allows both Verilator and GSIM
 * to share exact cycle-level timing without asynchronous CDC or SV BlackBoxes.
 */
class YuQuanDualChannel(
  val cpuWindowCycles:     Int = 30,
  val mcPosedgesPerWindow: Int = 8,
  val routeFifoDepth:      Int = 256,
  val bridgeFifoDepth:     Int = 256,
  val bankAware: Boolean = true
) extends Module {
  require(cpuWindowCycles > mcPosedgesPerWindow && mcPosedgesPerWindow > 0)
  require(routeFifoDepth >= 2 && isPow2(routeFifoDepth))
  require(bridgeFifoDepth >= 2 && isPow2(bridgeFifoDepth))

  val io = IO(new Bundle {
    val axi          = new YuQuanAxiIO
    val mcClk        = Input(Clock())
    val mcClkEn      = Output(Bool())
    val channelPerf = Output(Vec(2, new ChannelPerfSample))
    val trainingOver = Output(Bool())
    val prefetchEnable = Input(Bool())
    val prefetchEvents = Output(new PrefetchEvents)
    val dfi          = Vec(2, new YuQuanDfiHostIO)
  })

  private val axiChannelAddrBit = 6

  // Drop external address bit 6 (channel selector) before passing local address to mc_top.
  private def axiChannelLocalAddr(addr: UInt): UInt =
    Cat(0.U(1.W), addr(AXI_PARAM.AXI_ADDRW - 1, axiChannelAddrBit + 1), addr(axiChannelAddrBit - 1, 0))

  private def routeAddr(
    in:      DecoupledIO[YuQuanAxiAddrBits],
    outs:    Seq[DecoupledIO[YuQuanAxiAddrBits]],
    routeQs: Seq[DecoupledIO[Bool]]
  ): Unit = {
    val hold = Module(new Queue(new YuQuanAxiAddrBits, 1, pipe = false, flow = false))
    hold.io.enq <> in
    val sel         = hold.io.deq.bits.addr(axiChannelAddrBit)
    val targetReady = VecInit(outs.map(_.ready))(sel)
    val routeReady  = routeQs.map(_.ready).reduce(_ && _)
    val canIssue    = hold.io.deq.valid && targetReady && routeReady
    hold.io.deq.ready := targetReady && routeReady
    routeQs.foreach { q => q.valid := canIssue; q.bits := sel }
    outs.zipWithIndex.foreach { case (out, ch) =>
      out.valid     := canIssue && (sel === ch.U)
      out.bits      := hold.io.deq.bits
      out.bits.addr := axiChannelLocalAddr(hold.io.deq.bits.addr)
    }
  }

  private def routeBySel[T <: Data](
    in: DecoupledIO[T], outs: Seq[DecoupledIO[T]], routeQ: DecoupledIO[Bool], popCond: T => Bool
  ): Unit = {
    val sel = routeQ.bits
    in.ready     := routeQ.valid && VecInit(outs.map(_.ready))(sel)
    routeQ.ready := in.fire && popCond(in.bits)
    outs.zipWithIndex.foreach { case (out, ch) =>
      out.valid := in.valid && routeQ.valid && (sel === ch.U)
      out.bits  := in.bits
    }
  }

  private def mergeBySel[T <: Data](
    out: DecoupledIO[T], ins: Seq[DecoupledIO[T]], routeQ: DecoupledIO[Bool], popCond: T => Bool
  ): Unit = {
    val sel = routeQ.bits
    out.valid    := routeQ.valid && VecInit(ins.map(_.valid))(sel)
    out.bits     := VecInit(ins.map(_.bits))(sel)
    routeQ.ready := out.fire && popCond(out.bits)
    ins.zipWithIndex.foreach { case (in, ch) =>
      in.ready := out.ready && routeQ.valid && (sel === ch.U)
    }
  }

  // 1. Synchronous clock-enable phase accumulator (default: 3 GHz -> 800 MHz)
  private val accumW     = log2Ceil(cpuWindowCycles + mcPosedgesPerWindow)
  private val phaseAccum = RegInit(0.U(accumW.W))
  private val mcClkEnReg = RegInit(false.B)
  when(phaseAccum >= (cpuWindowCycles - mcPosedgesPerWindow).U(accumW.W)) {
    phaseAccum := phaseAccum + mcPosedgesPerWindow.U - cpuWindowCycles.U
    mcClkEnReg := true.B
  }.otherwise {
    phaseAccum := phaseAccum + mcPosedgesPerWindow.U
    mcClkEnReg := false.B
  }
  // Keep mcClk ticking during reset so synchronous-reset state inside mc_top resets cleanly.
  private val mcClkEn = reset.asBool || mcClkEnReg
  io.mcClkEn := mcClkEn

  // 2. Two mc_top channel bridges and broadcast APB auto-initializer
  private val channels = Seq.fill(2)(Module(new YuQuanChannelBridge(bridgeFifoDepth, log2Ceil(routeFifoDepth + 2))))
  private val apbInit  = withClockAndReset(io.mcClk, reset.asAsyncReset) { Module(new YuQuanApbInit) }
  apbInit.io.pready := channels.map(_.io.apbPready).reduce(_ && _)
  apbInit.io.prdata := Mux(
    apbInit.io.isPoll,
    channels.map(_.io.apbPrdata).reduce(_ & _),
    channels(0).io.apbPrdata
  )
  io.channelPerf := VecInit(channels.map(_.io.channelPerf))
  io.trainingOver := RegNext(apbInit.io.done, false.B)

  channels.zipWithIndex.foreach { case (ch, idx) =>
    ch.io.mcClk   := io.mcClk
    ch.io.mcClkEn := mcClkEn
    ch.io.apbCtrl := apbInit.io.ctrl
    ch.io.dfi     <> io.dfi(idx)
  }

  // Decode message envelopes and retain speculative data inside the controller.
  // Ordinary AXI IDs must stay below the reserved speculative token tail.
  // At most routeFifoDepth ordinary B owners plus one AW hold and one
  // not-yet-accepted AW offer, plus four local hints. Metadata is not a credit limit.
  private val prefetch = Module(new YuQuanPrefetchController(
    writeSlots = 1 << log2Ceil(routeFifoDepth + 6), externalNativeStore = true, bankAware = bankAware
  ))
  prefetch.io.up <> io.axi
  prefetch.io.enable := io.prefetchEnable
  io.prefetchEvents := prefetch.io.events
  channels.foreach { ch =>
    ch.io.bankPolicy := bankAware.B
    ch.io.promoted := prefetch.io.promoted
  }
  // Pulses count MC grants; occupancy and waits count bank-MC cycles.
  val bankEvents = channels.flatMap(_.io.bankEvents.toSeq)
  io.prefetchEvents.specPre := Mux(mcClkEn, PopCount(bankEvents.map(_.specPre)), 0.U)
  io.prefetchEvents.specAct := Mux(mcClkEn, PopCount(bankEvents.map(_.specAct)), 0.U)
  io.prefetchEvents.specRd := Mux(mcClkEn, PopCount(bankEvents.map(_.specRd)), 0.U)
  io.prefetchEvents.promotedRd := Mux(mcClkEn, PopCount(bankEvents.map(_.promotedRd)), 0.U)
  io.prefetchEvents.specYield := Mux(mcClkEn, PopCount(bankEvents.map(_.specYield)), 0.U)
  io.prefetchEvents.specWait := Mux(mcClkEn, PopCount(bankEvents.map(_.specWait)), 0.U)
  io.prefetchEvents.ordinaryBehindSpec := Mux(mcClkEn, PopCount(bankEvents.map(_.ordinaryBehindSpec)), 0.U)
  io.prefetchEvents.specOccupied := Mux(mcClkEn, PopCount(bankEvents.map(_.specOccupied)), 0.U)
  io.prefetchEvents.orderedDrain := Mux(mcClkEn, PopCount(bankEvents.map(_.orderedDrain)), 0.U)

  io.prefetchEvents.specPreRowRevisit := Mux(mcClkEn, PopCount(bankEvents.map(_.specPreRowRevisit)), 0.U)
  io.prefetchEvents.normalCmdWaitAfterSpec := Mux(mcClkEn, PopCount(bankEvents.map(_.normalCmdWaitAfterSpec)), 0.U)
  io.prefetchEvents.normalCasWaitAfterSpecRd := Mux(mcClkEn, PopCount(bankEvents.map(_.normalCasWaitAfterSpecRd)), 0.U)
  io.prefetchEvents.normalWaitSpecBank := Mux(mcClkEn, PopCount(bankEvents.map(_.normalWaitSpecBank)), 0.U)

  io.prefetchEvents.normalWaitSpecTiming := Mux(mcClkEn, PopCount(bankEvents.map(_.normalWaitSpecTiming)), 0.U)
  io.prefetchEvents.normalWaitSpecDataBus := Mux(mcClkEn, PopCount(bankEvents.map(_.normalWaitSpecDataBus)), 0.U)
  private val ev = prefetch.io.events
  private val phase = Module(new PrefetchBindPhase(channels.size))
  phase.io.issue.valid := ev.issued.orR
  phase.io.issue.bits := ev.issueIndex
  phase.io.bindIndex := ev.bindIndex
  for ((ch, i) <- channels.zipWithIndex) {
    // The channel arbiter grants at most one ACT and one RD per MC edge.
    val banks = ch.io.bankEvents.toSeq
    for ((dst, grants) <- Seq(phase.io.act(i) -> banks.map(_.specAct), phase.io.rd(i) -> banks.map(_.specRd))) {
      dst.valid := mcClkEn && grants.reduce(_ || _)
      dst.bits := Mux1H(grants, banks.map(_.hintIndex))
    }
  }
  private val boundNow = ev.inflightBind.orR && bankAware.B
  io.prefetchEvents.bindBeforeAct := boundNow && !phase.io.actSeen && !phase.io.rdSeen
  io.prefetchEvents.bindAfterAct := boundNow && phase.io.actSeen && !phase.io.rdSeen
  io.prefetchEvents.bindAfterRd := boundNow && phase.io.rdSeen
  io.prefetchEvents.bindPhaseUnknown := ev.inflightBind.orR && !bankAware.B

  val nativeStoreRouter = Module(new DualNativePrefetchRouter)
  nativeStoreRouter.io.up <> prefetch.io.nativeStore.get
  nativeStoreRouter.io.channel.zip(channels).foreach { case (out, channel) => out <> channel.io.prefetchStore }
  io.prefetchEvents.discardedOnReturn := prefetch.io.events.discardedOnReturn +& nativeStoreRouter.io.discardedFill.asUInt
  io.prefetchEvents.unusedSpecRd := ev.unusedSpecRd + nativeStoreRouter.io.discardedFill.asUInt
  io.prefetchEvents.backendUnsafeChannelCycles := PopCount(channels.map(_.io.prefetchIdleUnsafe))
  private val frontend = prefetch.io.down

  // 3. Dual-channel AXI4 routing and in-order response merging
  private val wRouteQ = Module(new Queue(Bool(), routeFifoDepth, pipe = false, flow = false))
  private val bRouteQ = Module(new Queue(Bool(), routeFifoDepth, pipe = false, flow = false))
  private val rRouteQ = Module(new Queue(Bool(), routeFifoDepth, pipe = false, flow = false))

  routeAddr(frontend.aw, channels.map(_.io.axi.aw), Seq(wRouteQ.io.enq, bRouteQ.io.enq))
  routeBySel(frontend.w, channels.map(_.io.axi.w), wRouteQ.io.deq, (w: YuQuanAxiWBits) => w.last)
  mergeBySel(frontend.b, channels.map(_.io.axi.b), bRouteQ.io.deq, (_: YuQuanAxiBBits) => true.B)
  private val readRouter = Module(new PrefetchReadRouter)
  readRouter.io.normal <> frontend.ar
  readRouter.io.speculative <> prefetch.io.speculative
  readRouter.io.channel.zip(channels).foreach { case (out, channel) => out <> channel.io.axi.ar }
  readRouter.io.route <> rRouteQ.io.enq
  prefetch.io.banks.foreach { banks =>
    for (ch <- channels.indices) {
      banks(ch).open := channels(ch).io.bankView.open
      banks(ch).safe := channels(ch).io.bankView.safe && io.trainingOver &&
        !wRouteQ.io.deq.valid && !bRouteQ.io.deq.valid && readRouter.io.ordinaryEmpty
    }
  }
  prefetch.io.backendIdle := io.trainingOver && channels.map(_.io.prefetchIdle).reduce(_ && _) &&
    !wRouteQ.io.deq.valid && !bRouteQ.io.deq.valid && !rRouteQ.io.deq.valid &&
    readRouter.io.ordinaryEmpty
  private val responseRouter = Module(new PrefetchResponseRouter)
  responseRouter.io.channel.zip(channels).foreach { case (in, channel) => in <> channel.io.axi.r }
  responseRouter.io.route <> rRouteQ.io.deq
  frontend.r <> responseRouter.io.out
  private val commands = Module(new DfiCommandObserver)
  commands.io.mcEdge := mcClkEn
  for (ch <- 0 until 2) {
    commands.io.command(ch).valid := io.dfi(ch).req.cmdValid(1, 0)
    commands.io.command(ch).kinds := io.dfi(ch).req.cmdKind(7, 0)
  }
  io.prefetchEvents.physicalReadCommands := commands.io.events.readCommands
  io.prefetchEvents.physicalWriteCommands := commands.io.events.writeCommands
  io.prefetchEvents.physicalActivateCommands := commands.io.events.activateCommands
  io.prefetchEvents.physicalPrechargeCommands := commands.io.events.prechargeCommands
  io.prefetchEvents.physicalRefreshCommands := commands.io.events.refreshCommands

}
