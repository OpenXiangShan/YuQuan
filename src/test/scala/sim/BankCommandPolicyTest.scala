package OpenMc.sim

import OpenMc._
import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec

class BankCommandPolicyTest extends AnyFlatSpec with ChiselSim {
  behavior of "Bank command policy"
  it should "yield before PRE, ACT and RD, retain the token and promote only the matching read" in {
    simulate(new CommandGen) { d =>
      val i = d.io
      val a = i.arb
      i.calDone.poke(true.B)
      i.prePolicy.poke(0.U)
      i.clspgTmInit.poke(0.U)
      i.requestID.rank.poke(0.U); i.requestID.BG.poke(0.U); i.requestID.BA.poke(0.U)
      i.refCtrl.block.poke(false.B); i.refCtrl.release.poke(false.B); i.refCtrl.preIss.poke(false.B)
      i.pendingSameRowHit.poke(false.B); i.ordinaryPending.poke(false.B)
      i.promoted.valid.poke(false.B); i.promoted.bits.poke(0.U)
      i.hint.bits.poke(42.U); i.hint.valid.poke(false.B)
      i.request.valid.poke(false.B)
      a.actResp.poke(false.B); a.casResp.poke(false.B); a.preResp.poke(false.B)
      def quiet(): Unit = {
        a.actReq.expect(false.B); a.casReq.expect(false.B); a.preReq.expect(false.B)
      }
      def offer(row: Int, token: Int, spec: Boolean = false, write: Boolean = false): Unit = {
        i.request.valid.poke(true.B); i.hint.valid.poke(spec.B)
        i.request.bits.cmdtype.poke((if (write) 0 else 1).U)
        val addr = i.request.bits.adr
        addr.rank.poke(0.U); addr.group.poke(0.U); addr.bank.poke(0.U)
        addr.row.poke(row.U); addr.col.poke((if (token == 10 || token == 11) 8 else 0).U); addr.cmdToken.poke(token.U)
      }
      def accept(): Unit = {
        i.request.ready.expect(true.B); d.clock.step()
        i.request.valid.poke(false.B); i.hint.valid.poke(false.B)
      }
      def grant(req: Bool, resp: Bool): Unit = {
        req.expect(true.B); resp.poke(true.B); d.clock.step(); resp.poke(false.B)
      }
      def act(): Unit = grant(a.actReq, a.actResp)
      def rd(token: Int): Unit = {
        a.casTok.expect(token.U); a.casRead.expect(true.B); grant(a.casReq, a.casResp)
      }
      // Ordinary baseline: one QUERY cycle, then ACT, then RD.
      offer(1, 7); accept(); quiet(); d.clock.step(); act(); rd(7)
      offer(2, 8, spec = true); accept(); d.clock.step(); a.preReq.expect(true.B)
      offer(1, 9); quiet(); i.events.specYield.expect(true.B); accept()
      d.clock.step(); rd(9)
      d.clock.step(); grant(a.preReq, a.preResp); a.actReq.expect(true.B)
      i.ordinaryPending.poke(true.B); quiet(); d.clock.step(3); quiet()
      offer(2, 10); accept(); i.ordinaryPending.poke(false.B); d.clock.step(); act(); rd(10)
      d.clock.step(); a.casReq.expect(true.B)
      offer(2, 11); quiet(); accept(); d.clock.step(); rd(11)
      i.ordinaryPending.poke(true.B); i.promoted.valid.poke(true.B); i.promoted.bits.poke(41.U)
      d.clock.step(); a.casReq.expect(true.B); a.speculative.expect(true.B)
      i.promoted.bits.poke(42.U); a.speculative.expect(false.B); a.casResp.poke(true.B)
      i.events.promotedRd.expect(true.B); rd(8); i.events.specOccupied.expect(false.B)
      i.promoted.valid.poke(false.B); i.ordinaryPending.poke(false.B)
      // A same-line write cannot bypass a parked read; accept on the RD edge.
      offer(2, 12, spec = true); accept(); offer(2, 13, write = true)
      i.request.ready.expect(false.B); d.clock.step(); a.casReq.expect(true.B)
      a.casResp.poke(true.B); i.events.orderedDrain.expect(true.B); accept(); a.casResp.poke(false.B)
      d.clock.step(); a.casRead.expect(false.B); a.casTok.expect(13.U); grant(a.casReq, a.casResp)
      // Refresh while waiting for RD invalidates the old row; replay must ACT again.
      offer(2, 14, spec = true); accept(); d.clock.step(); a.casReq.expect(true.B)
      i.refCtrl.block.poke(true.B); quiet(); d.clock.step(); i.refCtrl.ack.expect(true.B)
      i.refCtrl.preIss.poke(true.B); d.clock.step(); i.refCtrl.preIss.poke(false.B)
      i.refCtrl.block.poke(false.B); i.refCtrl.release.poke(true.B); d.clock.step()
      i.refCtrl.release.poke(false.B); d.clock.step(); act(); rd(14)
    }
  }

  it should "select an ordinary read over an older unbound hint and restore age priority after promotion" in {
    simulate(new CmdStation(4, new SplitCmdIO(7), StationOrg.PerBg, 1, 3)) { d =>
      val i = d.io
      i.cmdDetect.valid.poke(false.B); i.grant.poke(false.B)
      i.cmdOut.foreach(_.ready.poke(false.B))
      i.openRowProbe.foreach(_.valid.poke(false.B))
      i.deprioritize.foreach(_.valid.poke(false.B))
      val c = i.cmdIn.bits
      c.rank.poke(0.U); c.bank.poke(0.U); c.bg.poke(0.U); c.row.poke(1.U); c.pri.poke(0.U)
      i.cmdIn.valid.poke(true.B)
      for (t <- 1 to 2) { c.token.poke(t.U); c.col.poke(t.U); i.cmdIn.ready.expect(true.B); d.clock.step() }
      i.cmdIn.valid.poke(false.B); i.grant.poke(true.B)
      i.deprioritize(0).valid.poke(true.B); i.deprioritize(0).bits.poke(1.U)
      i.cmdOut(0).valid.expect(true.B); i.cmdOut(0).bits.token.expect(2.U)
      i.deprioritize(0).valid.poke(false.B); i.cmdOut(0).bits.token.expect(1.U)
    }
  }

  it should "keep a speculative ACT behind legal ordinary CAS and PRE on other banks" in {
    simulate(new TimingArb) { d =>
      val banks = d.io.cmdGen
      banks.foreach { b =>
        b.speculative.poke(false.B); b.actReq.poke(false.B); b.preReq.poke(false.B)
        b.casReq.poke(false.B); b.casRead.poke(true.B)
      }
      banks(0).actReq.poke(true.B); banks(0).speculative.poke(true.B)
      banks(1).casReq.poke(true.B); banks(2).preReq.poke(true.B)
      banks(0).actResp.expect(false.B); banks(1).casResp.expect(true.B)
      banks(1).casReq.poke(false.B)
      banks(0).actResp.expect(false.B); banks(2).preResp.expect(true.B)
      banks(2).preReq.poke(false.B); banks(0).actResp.expect(true.B)
      banks(1).casReq.poke(true.B); banks(0).speculative.poke(false.B)
      banks(0).actResp.expect(true.B); banks(1).casResp.expect(false.B)
    }
  }
}

class BankSchedulerTest extends AnyFlatSpec with ChiselSim {
  it should "track the hint by bank and ROB token, promote it and unblock a lone pending write" in {
    simulate(new Scheduler(WrentNum = 4, RdentNum = 4)) { d =>
      val i = d.io
      i.cmdInRead.cacheCmd.valid.poke(false.B); i.cmdInWrite.cacheCmd.valid.poke(false.B)
      val r = i.cmdInRead.filterCmd
      val w = i.cmdInWrite.filterCmd
      r.valid.poke(false.B); w.valid.poke(false.B)
      i.scgOpenRowState.foreach(_.valid.poke(false.B)); i.parked.foreach(_.poke(false.B))
      i.cmdOut.foreach(_.ready.poke(false.B)); i.promoted.valid.poke(false.B)
      val b = 27 // rank 1, group 2, bank 3
      def address(c: SplitCmdIO, t: Int): Unit = {
        c.rank.poke(1.U); c.bg.poke(2.U); c.bank.poke(3.U); c.row.poke(t.U)
        c.col.poke(0.U); c.token.poke(t.U); c.pri.poke(0.U)
      }
      i.hint.valid.poke(true.B); i.hint.bits.poke(200.U)
      r.valid.poke(true.B); address(r.bits, 5); r.ready.expect(true.B); d.clock.step()
      i.hint.valid.poke(false.B); address(r.bits, 6); r.ready.expect(true.B); d.clock.step()
      r.valid.poke(false.B); d.clock.step(4)
      val out = i.cmdOut(b)
      out.valid.expect(true.B); out.bits.token.expect(6.U); i.outHint(b).valid.expect(false.B)
      i.ordinaryPending(b).expect(true.B); i.ordinaryPending(11).expect(false.B)
      i.promoted.valid.poke(true.B); i.promoted.bits.poke(200.U)
      out.bits.token.expect(5.U); i.outHint(b).valid.expect(true.B); i.outHint(b).bits.expect(200.U)
      out.ready.poke(true.B); d.clock.step(); i.promoted.valid.poke(false.B)
      i.parked(b).poke(true.B); out.bits.token.expect(6.U); d.clock.step()
      i.ordinaryPending(b).expect(false.B)
      address(w.bits, 5); w.valid.poke(true.B); w.ready.expect(true.B); d.clock.step()
      w.valid.poke(false.B); out.ready.poke(false.B); d.clock.step(6)
      out.valid.expect(true.B); out.bits.isRd.expect(false.B); i.outHint(b).valid.expect(false.B)
      out.ready.poke(true.B); d.clock.step(); i.ordinaryPending(b).expect(false.B)
    }
  }
}
