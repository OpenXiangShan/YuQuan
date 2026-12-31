/***************************************************************************************
* Copyright (c) 2021-2026 Beijing Institute of Open Source Chip (BOSC)
* Copyright (c) 2020-2026 Institute of Computing Technology, Chinese Academy of Sciences (ICT，CAS)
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
package OpenMc
import chisel3.util._
import chisel3.experimental.BundleLiterals._
import chisel3._
import scopt.Read

class SchedulerSCGCmd(tokLen:Int) extends SplitCmdIO(tokLen) {
  val isRd = Bool()
}


class Scheduler(WrentNum:Int = BUNDLE_PARAM.WrSchedulerQueueDepth , RdentNum:Int = BUNDLE_PARAM.RdSchedulerQueueDepth, fTokLen:Int = 7, cTokLen:Int = 13 , WfTokLen:Int = 9, WcTokLen:Int = 15) extends Module with OSMCParameter {
  val bgNum  = math.pow(2, BG_WIDTH+RANK_WIDTH).toInt
  val baPerBg  = math.pow(2, BANK_WIDTH).toInt
  val allBankNum = bgNum * baPerBg
  val tokMax  = math.max(fTokLen, cTokLen)
  val org = StationOrg.PerBg

  val io = IO(new Bundle {
    val hint = Flipped(Valid(UInt(8.W)))
    val promoted = Flipped(Valid(UInt(8.W)))
    val outHint = Vec(allBankNum, Valid(UInt(8.W)))
    val parked = Input(Vec(allBankNum, Bool()))
    val ordinaryPending = Output(Vec(allBankNum, Bool()))
    val cmdInRead =Flipped(new Bundle {
        val filterCmd = Decoupled(new SplitCmdIO(fTokLen))
        val cacheCmd  = Decoupled(new SplitCmdIO(cTokLen))
      })
    val cmdInWrite = Flipped(new Bundle {
        val filterCmd = Decoupled(new SplitCmdIO(WfTokLen))
        val cacheCmd  = Decoupled(new SplitCmdIO(WcTokLen))
      })
    val cmdOut   = Vec(bgNum * baPerBg, Decoupled(new SchedulerSCGCmd(tokMax + 1)))
    val perf = Output(new OpenMc.sim.SchedulerPerfSample)
    val SchedulerQueueIsEmpty = Bool()
    val scgOpenRowState = Flipped(Vec(allBankNum, Valid(UInt(BUNDLE_PARAM.ROW_WIDTH.W))))
    val pendingSameRowHit = Output(Vec(allBankNum, Bool()))
  })
  val inAdapter = Module(new CmdDispatcher(fTokLen, cTokLen,WfTokLen, WcTokLen)).io
  val confCtrl  = Seq.fill(bgNum)(Module(new ConflictCtrl(gen = inAdapter.Cmd2Conf(0).bits.cloneType))).map(_.io)
  val rdSt = Seq.fill(bgNum)(Module(new CmdStation(entNum = RdentNum, gen = new SplitCmdIO(confCtrl(0).cmdOut.bits.token.getWidth){val isRd = Bool()}, org, 3, 14))).map(_.io)
  val wrSt = Seq.fill(bgNum)(Module(new CmdStation(entNum = WrentNum, gen = confCtrl(0).cmdOut.bits.cloneType, org, 2, WrentNum))).map(_.io)
  val rwSwitch = Module(new RWSwitch(org)).io
//------------------------------------------------------------
// Connect Submodules' Input
//------------------------------------------------------------
  // Adapter
  inAdapter.filterRcmd   <> io.cmdInRead.filterCmd
  inAdapter.filterWcmd   <> io.cmdInWrite.filterCmd
  inAdapter.cacheRcmd    <> io.cmdInRead.cacheCmd
  inAdapter.cacheWcmd    <> io.cmdInWrite.cacheCmd
  // conflict control
  confCtrl.zipWithIndex.foreach{case (ctrl, idx) => ctrl.cmdIn :<>= inAdapter.Cmd2Conf(idx)}
  for (i <- 0 until bgNum) {
    confCtrl(i).conflict(0) := rdSt(i).conflict
    confCtrl(i).conflict(1) := wrSt(i).conflict 
  }
  // r/w station
  for (i <- 0 until bgNum) {
    rdSt(i).cmdDetect := confCtrl(i).cmdDetect
    rdSt(i).cmdIn.bits.unsafe :<>= confCtrl(i).cmdOut.bits.unsafe
    rdSt(i).cmdIn.valid := confCtrl(i).cmdOut.valid && confCtrl(i).cmdOut.bits.isRd

    wrSt(i).cmdDetect := confCtrl(i).cmdDetect
    wrSt(i).cmdIn.bits :<>= confCtrl(i).cmdOut.bits
    wrSt(i).cmdIn.valid := confCtrl(i).cmdOut.valid && !confCtrl(i).cmdOut.bits.isRd

    confCtrl(i).cmdOut.ready := Mux(confCtrl(i).cmdOut.bits.isRd, rdSt(i).cmdIn.ready, wrSt(i).cmdIn.ready)
    for (j <- 0 until baPerBg) {
      val bankIdx = i * baPerBg + j
      // Admission allows at most one outstanding speculative line per bank.
      // Track it across the dispatcher and station without changing command widths.
      val read = io.cmdInRead.filterCmd
      val out = io.cmdOut(bankIdx)
      val live = RegInit(false.B)
      val token = Reg(UInt(fTokLen.W))
      val index = Reg(UInt(8.W))
      def here(c: SplitCmdIO): Bool = Cat(c.rank, c.bg, c.bank) === bankIdx.U
      val takeHint = read.fire && here(read.bits) && io.hint.valid
      val isHint = live && out.bits.isRd && out.bits.token === token
      io.outHint(bankIdx).valid := out.valid && isHint
      io.outHint(bankIdx).bits := index
      when(out.fire && isHint) { live := false.B }
      when(takeHint) {
        assert(!live, "two speculative reads in one bank")
        live := true.B
        token := read.bits.token
        index := io.hint.bits
      }
      val deprioritize = rdSt(i).deprioritize(j)
      deprioritize.valid := live && !(io.promoted.valid && io.promoted.bits === index)
      deprioritize.bits := token
      wrSt(i).deprioritize(j).valid := false.B
      wrSt(i).deprioritize(j).bits := 0.U
      val arrivals = Seq(read.fire && here(read.bits) && !io.hint.valid,
        io.cmdInRead.cacheCmd.fire && here(io.cmdInRead.cacheCmd.bits),
        io.cmdInWrite.filterCmd.fire && here(io.cmdInWrite.filterCmd.bits),
        io.cmdInWrite.cacheCmd.fire && here(io.cmdInWrite.cacheCmd.bits))
      val pending = RegInit(0.U(12.W))
      val sent = out.fire && !isHint
      pending := pending + PopCount(arrivals) - sent.asUInt
      assert(!sent || pending.orR || arrivals.reduce(_ || _))
      io.ordinaryPending(bankIdx) := pending.orR || arrivals.reduce(_ || _)
      rdSt(i).openRowProbe(j).valid := io.scgOpenRowState(bankIdx).valid
      rdSt(i).openRowProbe(j).bits := io.scgOpenRowState(bankIdx).bits
      wrSt(i).openRowProbe(j).valid := io.scgOpenRowState(bankIdx).valid
      wrSt(i).openRowProbe(j).bits := io.scgOpenRowState(bankIdx).bits
      io.pendingSameRowHit(bankIdx) := rdSt(i).pendingSameRowHit(j) || wrSt(i).pendingSameRowHit(j)
    }
  }
  rdSt.foreach(_.grant := rwSwitch.grantRead)
  wrSt.foreach(_.grant := rwSwitch.grantWrite)
  // rwSwitch
  rwSwitch.readUrgent   :<>= rdSt.map(_.conflict)
  // A lone write below the write watermark must not wait forever for a
  // parked read that is itself waiting for the write to drain.
  for (i <- 0 until bgNum) {
    val blocking = (0 until baPerBg).map(j =>
      io.parked(i * baPerBg + j) && wrSt(i).occupied(j)).reduce(_ || _)
    rwSwitch.writeUrgent(i) := wrSt(i).conflict || blocking
  }
  rwSwitch.readHigh     :<>= rdSt.map(_.high)
  rwSwitch.writeHigh    :<>= wrSt.map(_.high)
  rwSwitch.readLow      :<>= rdSt.map(_.low)
  rwSwitch.writeLow     :<>= wrSt.map(_.low)
//------------------------------------------------------------
// Output Connection
//------------------------------------------------------------
  io.cmdOut.foreach(_.valid := false.B)
  io.cmdOut.foreach(_.bits := DontCare)
  wrSt.foreach(_.cmdOut.foreach(_.ready := false.B))
  rdSt.foreach(_.cmdOut.foreach(_.ready := false.B))
  when(rwSwitch.grantRead) { // read
    for (i <- 0 until bgNum) {
      for (j <- 0 until baPerBg) {
        io.cmdOut(i * baPerBg + j).bits.unsafe :<>= rdSt(i).cmdOut(j).bits.unsafe
        io.cmdOut(i * baPerBg + j).valid := rdSt(i).cmdOut(j).valid
        rdSt(i).cmdOut(j).ready := io.cmdOut(i * baPerBg + j).ready
      }
    }
  }.elsewhen(rwSwitch.grantWrite) { // write
    for (i <- 0 until bgNum) {
      for (j <- 0 until baPerBg) {
        io.cmdOut(i * baPerBg + j) :<>= wrSt(i).cmdOut(j)
      }
    }
  }
//detect the number of cheduler queue entrys
val ReadVec = VecInit(Seq.fill(bgNum)(false.B))
val WriteVec = VecInit(Seq.fill(bgNum)(false.B))
dontTouch(ReadVec)
dontTouch(WriteVec)
for(i <- 0 until bgNum){
  ReadVec(i) := rdSt(i).VldentryNum.orR
}
for(i <- 0 until bgNum){
  WriteVec(i) := wrSt(i).VldentryNum.orR
}
io.SchedulerQueueIsEmpty := !(ReadVec.asUInt.orR) & !(WriteVec.asUInt.orR) 
  io.perf.schedulerEmptyCycles := io.SchedulerQueueIsEmpty
  io.perf.readStationCycles := VecInit(rdSt.flatMap(_.residence.toSeq)).reduceTree(_ +& _)
  io.perf.writeStationCycles := VecInit(wrSt.flatMap(_.residence.toSeq)).reduceTree(_ +& _)
  io.perf.readStationSamples := PopCount(rdSt.flatMap(_.cmdOut.map(_.fire)))
  io.perf.writeStationSamples := PopCount(wrSt.flatMap(_.cmdOut.map(_.fire)))
dontTouch(io.SchedulerQueueIsEmpty)

}
