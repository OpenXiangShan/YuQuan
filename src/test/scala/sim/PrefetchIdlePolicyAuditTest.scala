package OpenMc.sim

import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec

/** Strict-idle requirements; v5 characterization is preserved in analysis before/. */
class PrefetchIdlePolicyAuditTest extends AnyFlatSpec with ChiselSim {
  private def init(d: PrefetchReadCache): Unit = {
    d.io.enable.poke(true.B)
    d.io.backendIdle.poke(true.B)
    d.io.speculative.ready.poke(false.B)
    d.io.hint.valid.poke(false.B)
    d.io.hint.bits.poke(0.U)
    d.io.writeAccepted.valid.poke(false.B)
    d.io.writeAccepted.bits.firstLine.poke(0.U)
    d.io.writeAccepted.bits.lastLine.poke(0.U)
    d.io.activeWrites.foreach { w =>
      w.valid.poke(false.B)
      w.bits.firstLine.poke(0.U)
      w.bits.lastLine.poke(0.U)
    }
    d.io.up.aw.valid.poke(false.B)
    d.io.up.w.valid.poke(false.B)
    d.io.up.b.ready.poke(true.B)
    d.io.up.ar.valid.poke(false.B)
    d.io.up.r.ready.poke(true.B)
    d.io.down.aw.ready.poke(true.B)
    d.io.down.w.ready.poke(true.B)
    d.io.down.b.valid.poke(false.B)
    d.io.down.ar.ready.poke(false.B)
    d.io.down.r.valid.poke(false.B)
  }

  private def ar(d: PrefetchReadCache, id: Int, addr: BigInt): Unit = {
    d.io.up.ar.bits.id.poke(id.U)
    d.io.up.ar.bits.addr.poke(addr.U)
    d.io.up.ar.bits.len.poke(1.U)
    d.io.up.ar.bits.size.poke(5.U)
    d.io.up.ar.bits.burst.poke(1.U)
    d.io.up.ar.bits.user.poke(0.U)
    d.io.up.ar.bits.qos.poke(0.U)
    d.io.up.ar.valid.poke(true.B)
  }

  private def normalAccepted(d: PrefetchReadCache, addr: BigInt): Unit = {
    ar(d, 1, addr)
    d.io.down.ar.ready.poke(true.B)
    d.io.up.ar.ready.expect(true.B)
    d.io.down.ar.bits.id.expect(1.U)
    d.clock.step()
    d.io.up.ar.valid.poke(false.B)
    d.io.down.ar.ready.poke(false.B)
  }

  private def hint(d: PrefetchReadCache, addr: BigInt): Unit = {
    d.io.hint.bits.poke(addr.U)
    d.io.hint.valid.poke(true.B)
    d.io.events.admitted.expect(1.U)
    d.clock.step()
    d.io.hint.valid.poke(false.B)
  }

  behavior of "MAP3 bank-aware speculation"

  it should "protect pending row switches, allow independent banks and yield to a same-cycle demand" in {
    simulate(new PrefetchReadCache(entries = 16, maxInFlight = 4, normalSlots = 8, writeSlots = 4,
      bankAware = true)) { d =>
      init(d)
      d.io.backendIdle.poke(false.B)
      for (channel <- d.io.banks.get) {
        channel.safe.poke(true.B)
        channel.open.foreach { slot => slot.valid.poke(false.B); slot.bits.poke(0.U) }
      }
      val a = BigInt("80000000", 16)
      val b = a + (1 << 18)
      val open = d.io.banks.get(0).open(0)
      open.valid.poke(true.B)
      open.bits.poke((a >> 18).U)
      normalAccepted(d, a)
      d.io.speculative.ready.poke(true.B)
      hint(d, b + 512)
      d.io.speculative.valid.expect(false.B)
      d.io.events.bankConflictDrop.expect(1.U)
      d.clock.step()
      hint(d, a + 512)
      d.io.events.bankOpenHitIssue.expect(1.U)
      d.clock.step()
      hint(d, b + 128)
      d.io.events.bankIdleMissIssue.expect(1.U)
      d.clock.step()
      hint(d, b + 64)
      ar(d, 2, b + 64)
      d.io.down.ar.ready.poke(true.B)
      d.io.up.ar.ready.expect(true.B)
      d.io.down.ar.valid.expect(true.B)
      d.io.speculative.valid.expect(false.B)
      d.io.events.candidateSuperseded.expect(1.U)
      d.clock.step()
      ar(d, 3, b + 128)
      d.io.up.ar.ready.expect(true.B)
      d.io.down.ar.valid.expect(false.B)
      d.io.events.inflightBind.expect(1.U)
      d.clock.step()
    }
  }

  behavior of "strict-idle speculative policy"

  it should "reject hints while an ordinary read is outstanding" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 2, normalSlots = 8, writeSlots = 4)) { d =>
      init(d)
      normalAccepted(d, BigInt("80002000", 16))
      d.io.hint.bits.poke(BigInt("80001000", 16).U)
      d.io.hint.valid.poke(true.B)
      d.io.events.admitted.expect(0.U)
      d.io.events.admissionDrop.expect(1.U)
      d.clock.step()
      d.io.hint.valid.poke(false.B)
      d.io.events.issued.expect(0.U)
      d.io.down.ar.valid.expect(false.B)
    }
  }

  it should "reject a duplicate of a normal read already downstream" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 2, normalSlots = 8, writeSlots = 4)) { d =>
      init(d)
      val address = BigInt("80001000", 16)
      normalAccepted(d, address)
      d.io.hint.bits.poke(address.U)
      d.io.hint.valid.poke(true.B)
      d.io.events.admitted.expect(0.U)
      d.io.events.duplicate.expect(1.U)
      d.clock.step()
      d.io.hint.valid.poke(false.B)
      d.io.events.issued.expect(0.U)
    }
  }

  it should "never hold ordinary AR behind an uncommitted speculative candidate" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 2, normalSlots = 8, writeSlots = 4)) { d =>
      init(d)
      hint(d, BigInt("80001000", 16))
      d.io.down.ar.valid.expect(false.B)
      d.io.down.ar.ready.expect(false.B)
      d.io.speculative.valid.expect(true.B)
      d.clock.step()
      ar(d, 2, BigInt("80002000", 16))
      d.io.down.ar.ready.poke(true.B)
      d.io.speculative.ready.poke(true.B)
      d.io.speculative.valid.expect(false.B)
      d.io.down.ar.bits.id.expect(2.U)
      d.io.up.ar.ready.expect(true.B)
      d.clock.step()
      d.io.up.ar.ready.expect(true.B)
      d.io.down.ar.bits.id.expect(2.U)
    }
  }

  it should "reject hints while unrelated writes are active" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 2, normalSlots = 8, writeSlots = 4)) { d =>
      init(d)
      d.io.activeWrites(0).valid.poke(true.B)
      d.io.activeWrites(0).bits.firstLine.poke((BigInt("80002000", 16) >> 6).U)
      d.io.activeWrites(0).bits.lastLine.poke((BigInt("80002000", 16) >> 6).U)
      d.io.hint.bits.poke(BigInt("80001000", 16).U)
      d.io.hint.valid.poke(true.B)
      d.io.events.admitted.expect(0.U)
      d.clock.step()
      d.io.hint.valid.poke(false.B)
      d.io.events.issued.expect(0.U)
    }
  }
  it should "drop an uncommitted candidate when the backend stops being idle" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 1, normalSlots = 8, writeSlots = 4)) { d =>
      init(d)
      hint(d, BigInt("80001000", 16))
      d.io.speculative.valid.expect(true.B)
      d.io.backendIdle.poke(false.B)
      d.io.speculative.ready.poke(true.B)
      d.io.speculative.valid.expect(false.B)
      d.io.events.candidateBusyDrop.expect(1.U)
      d.io.events.candidateDropped.expect(1.U)
      d.clock.step()
      d.io.backendIdle.poke(true.B)
      d.io.speculative.valid.expect(false.B)
      println("IDLE_POLICY,candidate_busy_drop=1,speculative_fire=0,resurrected=false")
    }
  }

  it should "discard a candidate superseded by a same-line normal request in the same cycle" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 1, normalSlots = 8, writeSlots = 4)) { d =>
      init(d)
      hint(d, BigInt("80001000", 16))
      ar(d, 2, BigInt("80001000", 16))
      d.io.down.ar.ready.poke(true.B)
      d.io.speculative.ready.poke(true.B)
      d.io.events.candidateSuperseded.expect(1.U)
      d.io.events.candidateDropped.expect(1.U)
      d.io.events.issued.expect(0.U)
      d.io.up.ar.ready.expect(true.B)
      d.io.down.ar.bits.id.expect(2.U)
      d.clock.step()
      d.io.up.ar.valid.poke(false.B)
      d.io.speculative.valid.expect(false.B)
      println("IDLE_POLICY,same_line_superseded=1,normal_accept_delay=0,speculative_fire=0")
    }
  }

  it should "recognize an outstanding normal burst covering a hint beyond its first line" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 1, normalSlots = 8, writeSlots = 4)) { d =>
      init(d)
      ar(d, 1, BigInt("80001000", 16))
      d.io.up.ar.bits.len.poke(7.U)
      d.io.down.ar.ready.poke(true.B)
      d.clock.step()
      d.io.up.ar.valid.poke(false.B)
      d.io.hint.valid.poke(true.B)
      d.io.hint.bits.poke(BigInt("800010c0", 16).U)
      d.io.events.duplicate.expect(1.U)
      d.io.events.admitted.expect(0.U)
    }
  }

  it should "account admission and mutually exclusive rejection reasons exactly" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 2, normalSlots = 8, writeSlots = 4)) { d =>
      init(d)
      var received = BigInt(0); var admitted = BigInt(0); var duplicate = BigInt(0)
      var dropped = BigInt(0); var issued = BigInt(0)
      val names = Seq("rejectDisabled", "rejectNormalRead", "rejectNormalWrite",
        "rejectBackendBusy", "rejectNoCredit", "rejectConflict")
      val counts = scala.collection.mutable.Map(names.map(_ -> BigInt(0)): _*)
      def tick(): Unit = {
        def n(name: String): BigInt = d.io.events.elements(name).peek().litValue
        assert(n("received") == n("admitted") + n("duplicate") + n("admissionDrop"))
        assert(n("admissionDrop") == names.map(n).sum)
        received += n("received"); admitted += n("admitted"); duplicate += n("duplicate")
        dropped += n("admissionDrop"); issued += n("issued")
        names.foreach(k => counts(k) += n(k))
        d.io.events.normalArBlockedByPrefetch.expect(0.U)
        d.clock.step()
      }
      d.io.hint.valid.poke(true.B)
      d.io.hint.bits.poke(BigInt("80001000", 16).U)
      d.io.backendIdle.poke(false.B); tick()
      d.io.backendIdle.poke(true.B)
      d.io.activeWrites(0).valid.poke(true.B); tick()
      d.io.activeWrites(0).valid.poke(false.B)
      d.io.enable.poke(false.B); tick()
      d.io.enable.poke(true.B); tick() // admit line index 0
      d.io.hint.valid.poke(false.B)
      d.io.speculative.ready.poke(true.B); tick() // issue index 0
      d.io.speculative.ready.poke(false.B)
      d.io.hint.valid.poke(true.B)
      d.io.hint.bits.poke(BigInt("80001100", 16).U); tick() // filling-index conflict
      d.io.hint.bits.poke(BigInt("80001040", 16).U); tick() // admit index 1
      d.io.hint.valid.poke(false.B)
      d.io.speculative.ready.poke(true.B); tick() // issue index 1
      d.io.speculative.ready.poke(false.B)
      d.io.hint.valid.poke(true.B)
      d.io.hint.bits.poke(BigInt("80001080", 16).U); tick() // no credit
      ar(d, 1, BigInt("80002000", 16))
      d.io.down.ar.ready.poke(true.B); tick() // ordinary pressure
      d.io.up.ar.valid.poke(false.B)
      d.io.hint.bits.poke(BigInt("80002000", 16).U); tick() // normal duplicate
      assert(received == 9 && admitted == 2 && duplicate == 1 && dropped == 6 && issued == 2)
      names.foreach(k => assert(counts(k) == 1, s"$k=${counts(k)}"))
      println(s"IDLE_ACCOUNTING,received=$received,admitted=$admitted,duplicate=$duplicate,dropped=$dropped,speculative_fire=$issued,each_reject_reason=1,normal_management_delay=0")
    }
  }

}
