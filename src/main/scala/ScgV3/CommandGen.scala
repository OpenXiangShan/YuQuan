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

import chisel3._
import chisel3.util._
import chisel3.experimental.FlatIO
import chisel3.experimental.BundleLiterals._
import BUNDLE_PARAM._

class CmdGenArb extends Bundle {
    val speculative = Bool()
    val actReq  = Bool()
    val actResp = Flipped(Bool())
    val actRow  = UInt(BUNDLE_PARAM.ABITS.W)
    val actRank = UInt(BUNDLE_PARAM.RANK_WIDTH.W)

    val preReq  = Bool()
    val preRank = UInt(BUNDLE_PARAM.RANK_WIDTH.W)
    val preResp = Flipped(Bool())
    
    val casReq  = Bool()
    val casRank = UInt(BUNDLE_PARAM.RANK_WIDTH.W)
    val casResp = Flipped(Bool())
    val casRead = Bool()
    val casCol  = UInt(BUNDLE_PARAM.COL_WIDTH.W)
    val casTok = UInt(BUNDLE_PARAM.TOKENBITS.W)
}

class CmdGenStatis extends Bundle {
    val actCnt = UInt(32.W)
    val preCnt = UInt(32.W)
    val casCnt = UInt(32.W)
    val clspgZeroCnt = UInt(32.W)
}

class CommandGen extends Module{
    val io = IO(new Bundle{
        val hint = Flipped(Valid(UInt(8.W)))
        val promoted = Flipped(Valid(UInt(8.W)))
        val ordinaryPending = Input(Bool())
        val events = Output(new OpenMc.sim.BankIssueEvents)
        val calDone        = Flipped(Bool())
        val request        = Flipped(Decoupled(new fifo_adr(3)))
        val requestID      = Flipped(new Bundle {val rank = UInt(RANK_WIDTH.W)
                                                 val BG   = UInt(BG_WIDTH.W)
                                                 val BA   = UInt(BANK_WIDTH.W)})
        val arb            = new CmdGenArb
        val refCtrl        = Flipped(new RefCmdGenIO)
        val clspgTmInit    = Input(UInt(9.W))
        val prePolicy      = Input(UInt(2.W))
        val pendingSameRowHit = Input(Bool())
        val openRowState   = Valid(UInt(BUNDLE_PARAM.ROW_WIDTH.W))
        val perf = Output(new OpenMc.sim.BankPerfSample)
        val statis         = Output(new CmdGenStatis)
    })


    object FSM extends ChiselEnum{   
        val REF        = 0.U(3.W)  
        val QUERY_ROW  = 1.U(3.W) 
        val PRE_ISSUE  = 2.U(3.W) 
        val ACT_ISSUE  = 3.U(3.W) 
        val CAS_ISSUE  = 4.U(3.W)
    }
    val state  = RegInit(FSM.QUERY_ROW)

    val rowState = RegInit(new Bundle{
        val row   = UInt(BUNDLE_PARAM.ABITS.W)
        val valid  = Bool()
    }.Lit(
        _.row -> 0.U,
        _.valid -> false.B
    ))


    val curReq = Module(new Queue(io.request.bits.cloneType, 1, pipe = true))
    // A speculative read already owns a ROB token. Park it rather than
    // dropping it or occupying the ordinary one-entry pipe while it waits.
    val parked = RegInit(false.B)
    val saved = Reg(io.request.bits.cloneType)
    val index = Reg(UInt(8.W))
    val active = parked && !curReq.io.deq.valid
    val bound = io.promoted.valid && io.promoted.bits === index
    val ordinary = io.request.valid && !io.hint.valid
    val sameLine = ordinary && saved.adr.row === io.request.bits.adr.row &&
        saved.adr.col === io.request.bits.adr.col
    // A younger same-line command must not pass an older read (especially a write).
    val drain = active && (bound || sameLine)
    val yieldNow = active && !drain && ordinary
    val rowHit = rowState.valid && saved.adr.row === rowState.row
    val waitForBank = active && !drain && ((io.ordinaryPending && !rowHit) || ordinary)
    val blocked = waitForBank || (active && io.refCtrl.block)
    val current = Mux(active, saved, curReq.io.deq.bits)
    val valid = curReq.io.deq.valid || active
    val complete = state === FSM.CAS_ISSUE && io.arb.casResp
    // Do not replace a finishing ordinary request ahead of a bound/ordered
    // parked read. It must get the bank on the following cycle.
    val canQueue = !parked || !(bound || sameLine) || (active && complete)
    curReq.io.enq.valid := ordinary && canQueue
    curReq.io.enq.bits := io.request.bits
    curReq.io.deq.ready := complete && !active
    io.request.ready := Mux(io.hint.valid, !parked, curReq.io.enq.ready && canQueue)
    when(io.request.fire && io.hint.valid) {
        assert(io.request.bits.cmdtype === 1.U)
        parked := true.B
        saved := io.request.bits
        index := io.hint.bits
    }
    when(active && complete) { parked := false.B }

    //performance counter
    val HitNumPerBA = RegInit(0.U(32.W))
    val RsqNumPerBA = RegInit(0.U(32.W))
    dontTouch(HitNumPerBA)
    dontTouch(RsqNumPerBA)    
    val clspage_timer = RegInit(0.U(9.W))

    // command counters
    val statis = RegInit(new CmdGenStatis().Lit(
        _.actCnt -> 0.U,
        _.preCnt -> 0.U,
        _.casCnt -> 0.U,
        _.clspgZeroCnt -> 0.U
    ))
    dontTouch(statis)

    // Close-page policy:
    // prePolicy = 0: open-page (never auto-precharge)
    // prePolicy = 1: static timeout close-page (count down, reset on CAS)
    // prePolicy = 2: dynamic close-page (TODO)
    val timerEnable = io.prePolicy === 1.U
    val incomingSameRowHit = io.request.valid && rowState.valid && io.request.bits.adr.row === rowState.row

    when(rowState.valid && timerEnable) {
        when(state === FSM.CAS_ISSUE && io.arb.casResp) {
            clspage_timer := io.clspgTmInit
        }.elsewhen(clspage_timer =/= 0.U) {
            clspage_timer := clspage_timer - 1.U
        }
    }.otherwise {
        clspage_timer := io.clspgTmInit
    }

    // Classify once at the first unblocked row query, never again after refresh.
    // The old request retires before a simultaneous replacement starts its timer.
    val perfTick = RegInit(0.U(32.W))
    perfTick := perfTick + 1.U
    val perfStart = RegEnable(perfTick, curReq.io.enq.fire)
    val perfRead = curReq.io.deq.bits.cmdtype === 1.U
    val perfHit = rowState.valid && curReq.io.deq.bits.adr.row === rowState.row
    val queried = RegInit(false.B)
    val firstQuery = curReq.io.deq.valid && state === FSM.QUERY_ROW && !io.refCtrl.block && !queried
    when(firstQuery) { queried := true.B }
    when(curReq.io.enq.fire) { queried := false.B }
    io.perf.readRowHit := firstQuery && perfRead && perfHit
    io.perf.readRowClosed := firstQuery && perfRead && !rowState.valid
    io.perf.readRowConflict := firstQuery && perfRead && rowState.valid && !perfHit
    io.perf.writeRowHit := firstQuery && !perfRead && perfHit
    io.perf.writeRowClosed := firstQuery && !perfRead && !rowState.valid
    io.perf.writeRowConflict := firstQuery && !perfRead && rowState.valid && !perfHit
    io.perf.readNeedAct := curReq.io.deq.valid && perfRead && io.arb.actResp
    io.perf.readNeedPre := curReq.io.deq.valid && perfRead && io.arb.preResp
    io.perf.readBankSamples := curReq.io.deq.fire && perfRead
    io.perf.writeBankSamples := curReq.io.deq.fire && !perfRead
    io.perf.readBankCycles := Mux(io.perf.readBankSamples, perfTick - perfStart, 0.U)
    io.perf.writeBankCycles := Mux(io.perf.writeBankSamples, perfTick - perfStart, 0.U)

    // state transition logic
    switch(state) {
        is(FSM.QUERY_ROW) {
            when(io.refCtrl.block) {
                state := FSM.REF
            }.elsewhen(valid && !blocked){
                when(!rowState.valid) {
                    state := FSM.ACT_ISSUE
                }.elsewhen(current.adr.row === rowState.row)  {
                    state := FSM.CAS_ISSUE
                    HitNumPerBA := HitNumPerBA + 1.U // hit counter add 
                }.otherwise{
                    state := FSM.PRE_ISSUE 
                }
            }.elsewhen(!valid && rowState.valid && timerEnable && clspage_timer === 0.U && !io.pendingSameRowHit && !incomingSameRowHit) {
                state := FSM.PRE_ISSUE
                statis.clspgZeroCnt := statis.clspgZeroCnt + 1.U
            }
        }

        is (FSM.PRE_ISSUE) {
            when(io.refCtrl.block) {
                state := FSM.REF
            }.elsewhen(io.arb.preResp) {
                state := Mux(valid, FSM.ACT_ISSUE, FSM.QUERY_ROW)
                rowState.valid := false.B
                statis.preCnt := statis.preCnt + 1.U
            }
        }

        is (FSM.ACT_ISSUE) {
            when(io.refCtrl.block) {
                state := FSM.REF
            }.elsewhen(io.arb.actResp) {
                state := FSM.CAS_ISSUE
                rowState.valid := true.B
                rowState.row := current.adr.row
                statis.actCnt := statis.actCnt + 1.U
            }
        }

        is (FSM.CAS_ISSUE) {
            when(io.arb.casResp) {
                state := FSM.QUERY_ROW
                statis.casCnt := statis.casCnt + 1.U
                RsqNumPerBA := RsqNumPerBA + 1.U // request counter add
            }
        }

        is (FSM.REF) {
            rowState.valid := Mux(io.refCtrl.preIss,false.B,rowState.valid)
            when(io.refCtrl.release) {
                state := FSM.QUERY_ROW
            }
        }
    }

    // Re-query the actual open row after every interruption. Never undo
    // acknowledged PRE/ACT or withdraw an RD after the timing arbiter grants it.
    when(active && state =/= FSM.REF && blocked) {
        state := Mux(io.refCtrl.block, FSM.REF, FSM.QUERY_ROW)
    }
    io.arb.speculative := active && !drain
    io.arb.actReq := !blocked && state === FSM.ACT_ISSUE
    io.arb.preReq := !blocked && state === FSM.PRE_ISSUE
    io.arb.casReq := !blocked && state === FSM.CAS_ISSUE
    
    // Observational only: revisit and wait overlap are not causal delay estimates.
    io.events.hintIndex := index
    io.events.normalWaitSpecDataBus := false.B // populated at the timing arbiter
    io.events.normalWaitSpecTiming := false.B // populated at the timing arbiter
    val closedRow = RegEnable(rowState.row, io.events.specPre && rowState.valid)
    val watchRow = RegInit(false.B)
    when(io.events.specPre && rowState.valid) { watchRow := true.B }
    // Sample at admission, before the ordinary request can close the new row itself.
    when(io.refCtrl.preIss || curReq.io.enq.fire) { watchRow := false.B }
    io.events.specPreRowRevisit := watchRow && curReq.io.enq.fire && io.request.bits.adr.row === closedRow
    val lastWasSpec = RegInit(false.B)
    val lastWasSpecRd = RegInit(false.B)
    when(io.arb.preResp || io.arb.actResp || io.arb.casResp || io.refCtrl.preIss) {
        lastWasSpec := active && !bound && !io.refCtrl.preIss
        lastWasSpecRd := io.events.specRd
    }
    val casWait = io.arb.casReq && !io.arb.casResp
    io.events.normalCmdWaitAfterSpec := curReq.io.deq.valid && lastWasSpec &&
        (casWait || (io.arb.actReq && !io.arb.actResp) || (io.arb.preReq && !io.arb.preResp))
    io.events.normalCasWaitAfterSpecRd := curReq.io.deq.valid && lastWasSpecRd && casWait
    io.events.normalWaitSpecBank := ordinary && !canQueue && curReq.io.enq.ready && !bound
    io.events.specPre := active && !bound && io.arb.preResp
    io.events.specAct := active && !bound && io.arb.actResp
    io.events.specRd := active && !bound && complete
    io.events.promotedRd := active && bound && complete
    io.events.specYield := yieldNow && io.request.fire
    io.events.specWait := waitForBank
    io.events.ordinaryBehindSpec := active && !bound && ordinary && !io.request.ready
    io.events.specOccupied := parked
    io.events.orderedDrain := active && sameLine && !bound && complete
    when(blocked) { assert(!io.arb.actResp && !io.arb.preResp && !io.arb.casResp) }

    io.arb.actRank:= io.requestID.rank
    io.arb.preRank:= io.requestID.rank
    io.arb.casRank:= io.requestID.rank

    io.arb.actRow  := Mux(valid,current.adr.row     , 0.U.asTypeOf(current.adr.row))
    io.arb.casRead := Mux(valid,current.cmdtype     , 0.U.asTypeOf(current.cmdtype))
    io.arb.casCol  := Mux(valid,current.adr.col     , 0.U.asTypeOf(current.adr.col))
    io.arb.casTok  := Mux(valid,current.adr.cmdToken, 0.U.asTypeOf(current.adr.cmdToken))
    
    io.refCtrl.ack := state === FSM.REF
    io.openRowState.valid := rowState.valid
    io.openRowState.bits := rowState.row

    io.statis.actCnt := statis.actCnt
    io.statis.preCnt := statis.preCnt
    io.statis.casCnt := statis.casCnt
    io.statis.clspgZeroCnt := statis.clspgZeroCnt


}
