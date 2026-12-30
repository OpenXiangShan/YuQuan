package OpenMc.sim

import chisel3._
import chisel3.simulator.Exceptions.AssertionFailed
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec

import scala.collection.mutable
import scala.util.Random

class PrefetchWriteIngressTest extends AnyFlatSpec with ChiselSim {
  private val pendingReturns = mutable.Map.empty[PrefetchWriteIngress, mutable.Queue[(Int, Int, Int)]]
  private def driveReturns(d: PrefetchWriteIngress): Unit = {
    val queue = pendingReturns(d)
    d.io.down.b.valid.poke(queue.nonEmpty.B)
    queue.headOption.foreach { case (id, resp, user) =>
      d.io.down.b.bits.id.poke(id.U)
      d.io.down.b.bits.resp.poke(resp.U)
      d.io.down.b.bits.user.poke(user.U)
    }
  }
  private def cycle(d: PrefetchWriteIngress): Unit = {
    val retire = d.io.down.b.valid.peek().litToBoolean && d.io.down.b.ready.peek().litToBoolean
    d.clock.step()
    if (retire) { pendingReturns(d).dequeue(); driveReturns(d) }
  }
  private val fullStrobe = (BigInt(1) << 32) - 1

  private def init(d: PrefetchWriteIngress): Unit = {
    pendingReturns(d) = mutable.Queue.empty
    d.io.up.aw.valid.poke(false.B)
    driveAw(d, 0, 0, hint = false)
    d.io.up.w.valid.poke(false.B)
    driveW(d, 0, last = true, hint = false)
    d.io.up.b.ready.poke(false.B)
    d.io.up.ar.valid.poke(false.B)
    d.io.up.ar.bits.id.poke(0.U)
    d.io.up.ar.bits.addr.poke(0.U)
    d.io.up.ar.bits.len.poke(0.U)
    d.io.up.ar.bits.size.poke(5.U)
    d.io.up.ar.bits.burst.poke(1.U)
    d.io.up.ar.bits.user.poke(0.U)
    d.io.up.ar.bits.qos.poke(0.U)
    d.io.up.r.ready.poke(true.B)
    d.io.down.aw.ready.poke(true.B)
    d.io.down.w.ready.poke(true.B)
    d.io.down.b.valid.poke(false.B)
    d.io.down.b.bits.id.poke(0.U)
    d.io.down.b.bits.resp.poke(0.U)
    d.io.down.b.bits.user.poke(0.U)
    d.io.down.ar.ready.poke(true.B)
    d.io.down.r.valid.poke(false.B)
    d.io.down.r.bits.id.poke(0.U)
    d.io.down.r.bits.data.poke(0.U)
    d.io.down.r.bits.resp.poke(0.U)
    d.io.down.r.bits.last.poke(false.B)
    d.io.down.r.bits.user.poke(0.U)
  }

  private def await(d: PrefetchWriteIngress, channel: String)(ready: => Boolean): Unit = {
    var cycles = 0
    while (!ready && cycles < 40) { cycle(d); cycles += 1 }
    assert(ready, s"Timed out waiting for $channel")
  }

  private def driveAw(
    d: PrefetchWriteIngress,
    id: Int,
    address: BigInt,
    hint: Boolean,
    len: Int = 0,
    size: Int = 5,
    burst: Int = 1
  ): Unit = {
    d.io.up.aw.bits.id.poke(id.U)
    d.io.up.aw.bits.addr.poke(address.U)
    d.io.up.aw.bits.len.poke(len.U)
    d.io.up.aw.bits.size.poke(size.U)
    d.io.up.aw.bits.burst.poke(burst.U)
    d.io.up.aw.bits.user.poke((if (hint) 1 else 0).U)
    d.io.up.aw.bits.qos.poke((id & 15).U)
  }

  private def aw(
    d: PrefetchWriteIngress,
    id: Int,
    address: BigInt,
    hint: Boolean,
    len: Int = 0,
    size: Int = 5,
    burst: Int = 1
  ): Unit = {
    driveAw(d, id, address, hint, len, size, burst)
    d.io.up.aw.valid.poke(true.B)
    await(d, "upstream AWREADY")(d.io.up.aw.ready.peek().litToBoolean)
    if (d.io.down.aw.valid.peek().litToBoolean) d.io.down.aw.bits.user.expect(0.U)
    d.clock.step()
    d.io.up.aw.valid.poke(false.B)
  }

  private def driveW(d: PrefetchWriteIngress, data: Int, last: Boolean, hint: Boolean): Unit = {
    d.io.up.w.bits.data.poke(data.U)
    d.io.up.w.bits.strb.poke((if (hint) BigInt(0) else fullStrobe).U)
    d.io.up.w.bits.last.poke(last.B)
    d.io.up.w.bits.user.poke((data & 1).U)
  }

  private def w(
    d: PrefetchWriteIngress,
    data: Int,
    last: Boolean,
    hint: Boolean,
    emitHint: Boolean = true
  ): Unit = {
    driveW(d, data, last, hint)
    d.io.up.w.valid.poke(true.B)
    await(d, "upstream WREADY")(d.io.up.w.ready.peek().litToBoolean)
    d.io.down.w.valid.expect((!hint).B)
    d.io.hint.valid.expect((hint && emitHint && last).B)
    if (!hint) {
      d.io.down.w.bits.data.expect(data.U)
      d.io.down.w.bits.strb.expect(fullStrobe.U)
      d.io.down.w.bits.last.expect(last.B)
      d.io.down.w.bits.user.expect((data & 1).U)
    }
    d.clock.step()
    d.io.up.w.valid.poke(false.B)
  }

  private def returned(d: PrefetchWriteIngress, id: Int, resp: Int = 0, user: Int = 0): Unit = {
    pendingReturns(d).enqueue((id, resp, user))
    driveReturns(d)
  }

  private def takeB(d: PrefetchWriteIngress, id: Int, resp: Int = 0, user: Int = 0): Unit = {
    d.io.up.b.ready.poke(true.B)
    await(d, "upstream BVALID")(d.io.up.b.valid.peek().litToBoolean)
    d.io.up.b.bits.id.expect(id.U)
    d.io.up.b.bits.resp.expect(resp.U)
    d.io.up.b.bits.user.expect(user.U)
    cycle(d)
    d.io.up.b.ready.poke(false.B)
  }

  behavior of "PrefetchWriteIngress"

  it should "forward W before downstream AW acceptance when AWREADY waits for WVALID" in {
    simulate(new PrefetchWriteIngress(4)) { d =>
      init(d)
      d.io.down.aw.ready.poke(false.B)
      driveAw(d, 5, 0x80001000L, hint = false)
      driveW(d, 11, last = true, hint = false)
      d.io.up.aw.valid.poke(true.B)
      d.io.up.w.valid.poke(true.B)
      d.io.up.aw.ready.expect(false.B)
      d.io.down.aw.valid.expect(true.B)
      d.io.down.w.valid.expect(true.B)
      d.io.up.w.ready.expect(true.B)
      d.clock.step() // W progresses without prematurely accepting AW upstream.
      d.io.up.w.valid.poke(false.B)
      d.io.down.aw.bits.addr.expect(0x80001000L.U)
      d.io.down.aw.ready.poke(true.B)
      d.io.up.aw.ready.expect(true.B)
      d.clock.step()
      d.io.up.aw.valid.poke(false.B)
      returned(d, 5, resp = 2, user = 1)
      takeB(d, 5, resp = 2, user = 1)
    }
  }

  it should "return a different-ID hint without waiting for an older DDR write" in {
    simulate(new PrefetchWriteIngress(4)) { d =>
      init(d)
      aw(d, 5, 0x80002000L, hint = false)
      w(d, 11, last = true, hint = false)
      aw(d, 9, 0x80003000L, hint = true)
      w(d, 0, last = true, hint = true)
      d.io.down.b.valid.expect(false.B)
      takeB(d, 9)
      assert(d.io.activeWrites.count(_.valid.peek().litToBoolean) == 1)
      returned(d, 5)
      takeB(d, 5)
    }
  }

  it should "reject ordinary WRAP bursts rather than publish an incomplete range" in {
    val failure = intercept[AssertionFailed] {
      simulate(new PrefetchWriteIngress(4)) { d =>
        init(d)
        driveAw(d, 5, 0x80000040L, hint = false, len = 3, burst = 2)
        d.io.up.aw.valid.poke(true.B)
        d.io.up.aw.ready.expect(true.B)
        d.clock.step()
      }
    }
    assert(failure.simulatorOutput.contains("Ordinary writes require INCR bursts"))
  }

  it should "consume hints locally and hold their B stable until accepted" in {
    simulate(new PrefetchWriteIngress(4)) { d =>
      init(d)
      d.io.down.aw.ready.poke(false.B)
      d.io.down.w.ready.poke(false.B)
      aw(d, 9, 0x80001000L, hint = true)
      d.io.down.aw.valid.expect(false.B)
      d.io.up.b.valid.expect(false.B)
      d.clock.step(3)
      w(d, 0, last = true, hint = true)
      for (_ <- 0 until 4) {
        d.io.up.b.valid.expect(true.B)
        d.io.up.b.bits.id.expect(9.U)
        d.io.up.b.bits.resp.expect(0.U)
        d.io.up.b.bits.user.expect(0.U)
        d.io.down.aw.valid.expect(false.B)
        d.io.down.w.valid.expect(false.B)
        d.io.hint.valid.expect(false.B)
        d.clock.step()
      }
      takeB(d, 9)
      d.io.up.b.valid.expect(false.B)
    }
  }

  it should "backpressure W arriving before AW without sending unsolicited write data" in {
    simulate(new PrefetchWriteIngress(4)) { d =>
      init(d)
      driveW(d, 0, last = true, hint = true)
      d.io.up.w.valid.poke(true.B)
      d.io.up.w.ready.expect(false.B)
      d.io.down.w.valid.expect(false.B)
      d.clock.step(2)
      driveAw(d, 9, 0x80001000L, hint = true)
      d.io.up.aw.valid.poke(true.B)
      d.io.up.aw.ready.expect(true.B)
      d.io.hint.valid.expect(true.B) // W can now complete in the AW acceptance cycle.
      d.clock.step()
      d.io.up.aw.valid.poke(false.B)
      d.io.up.w.valid.poke(false.B)
      takeB(d, 9)
    }
  }

  it should "preserve same-ID B order across hints and reordered downstream responses" in {
    simulate(new PrefetchWriteIngress(8)) { d =>
      init(d)
      aw(d, 5, 0x80002000L, hint = false, len = 1)
      aw(d, 5, 0x80003000L, hint = true)
      aw(d, 5, 0x80004000L, hint = false)
      aw(d, 6, 0x80005000L, hint = false)
      w(d, 11, last = false, hint = false)
      w(d, 22, last = true, hint = false)
      w(d, 0, last = true, hint = true)
      w(d, 33, last = true, hint = false)
      w(d, 44, last = true, hint = false)
      d.io.up.b.valid.expect(false.B)
      returned(d, 6, resp = 3, user = 1)
      takeB(d, 6, resp = 3, user = 1)
      d.io.up.b.valid.expect(false.B)
      returned(d, 5, resp = 2, user = 1)
      returned(d, 5, resp = 0, user = 1)
      takeB(d, 5, resp = 2, user = 1)
      takeB(d, 5)
      takeB(d, 5, resp = 0, user = 1)
      d.io.up.b.valid.expect(false.B)
    }
  }

  it should "keep a stalled B selected when an older slot becomes response-ready" in {
    simulate(new PrefetchWriteIngress(4)) { d =>
      init(d)
      aw(d, 5, 0x80002000L, hint = false)
      aw(d, 9, 0x80003000L, hint = true)
      w(d, 11, last = true, hint = false)
      w(d, 0, last = true, hint = true)
      d.io.up.b.valid.expect(true.B)
      d.io.up.b.bits.id.expect(9.U)
      d.clock.step()
      returned(d, 5, resp = 2, user = 1)
      for (_ <- 0 until 5) {
        d.io.up.b.valid.expect(true.B)
        d.io.up.b.bits.id.expect(9.U)
        d.io.up.b.bits.resp.expect(0.U)
        d.io.up.b.bits.user.expect(0.U)
        d.clock.step()
      }
      takeB(d, 9)
      takeB(d, 5, resp = 2, user = 1)
    }
  }

  it should "exclude a simultaneously retired same-ID response from a new transaction's age mask" in {
    simulate(new PrefetchWriteIngress(2)) { d =>
      init(d)
      aw(d, 9, 0x80001000L, hint = true)
      w(d, 0, last = true, hint = true)
      driveAw(d, 9, 0x80002000L, hint = true)
      d.io.up.aw.valid.poke(true.B)
      d.io.up.b.ready.poke(true.B)
      d.io.up.aw.ready.expect(true.B)
      d.io.up.b.valid.expect(true.B)
      d.io.up.b.bits.id.expect(9.U)
      d.clock.step()
      d.io.up.aw.valid.poke(false.B)
      d.io.up.b.ready.poke(false.B)
      w(d, 0, last = true, hint = true)
      takeB(d, 9)
      d.io.up.b.valid.expect(false.B)
    }
  }

  it should "forward an unmarked zero-strobe write and wait for its real downstream B" in {
    simulate(new PrefetchWriteIngress(2)) { d =>
      init(d)
      aw(d, 5, 0x80001000L, hint = false)
      driveW(d, 0, last = true, hint = true)
      d.io.up.w.valid.poke(true.B)
      d.io.up.w.ready.expect(true.B)
      d.io.down.aw.valid.expect(false.B) // The transparent AW already handshook.
      d.io.down.w.valid.expect(true.B)
      d.io.down.w.bits.strb.expect(0.U)
      d.io.hint.valid.expect(false.B)
      d.clock.step()
      d.io.up.w.valid.poke(false.B)
      d.clock.step(3)
      d.io.up.b.valid.expect(false.B)
      returned(d, 5)
      takeB(d, 5)
    }
  }

  it should "hold offered AW and ordinary W payloads stable under independent stalls" in {
    simulate(new PrefetchWriteIngress(4)) { d =>
      init(d)
      d.io.down.aw.ready.poke(false.B)
      d.io.down.w.ready.poke(false.B)
      driveAw(d, 5, 0x80001000L, hint = false, len = 1)
      d.io.up.aw.valid.poke(true.B)
      driveW(d, 11, last = false, hint = false)
      d.io.up.w.valid.poke(true.B)
      for (_ <- 0 until 3) {
        d.io.down.aw.valid.expect(true.B)
        d.io.down.aw.bits.addr.expect(0x80001000L.U)
        d.io.down.w.valid.expect(true.B)
        d.io.down.w.bits.data.expect(11.U)
        d.io.up.aw.ready.expect(false.B)
        d.io.up.w.ready.expect(false.B)
        d.clock.step()
      }
      d.io.down.w.ready.poke(true.B)
      d.clock.step()
      d.io.up.w.valid.poke(false.B)
      d.io.down.aw.ready.poke(true.B)
      d.clock.step()
      d.io.up.aw.valid.poke(false.B)
      w(d, 22, last = true, hint = false)
      returned(d, 5)
      takeB(d, 5)
    }
  }

  it should "track accepted ordinary ranges through B stalls including unaligned top-address writes" in {
    simulate(new PrefetchWriteIngress(4)) { d =>
      init(d)
      val address = (BigInt(1) << OpenMc.AXI_PARAM.AXI_ADDRW) - 1
      driveAw(d, 5, address, hint = false)
      d.io.up.aw.valid.poke(true.B)
      d.io.writeAccepted.valid.expect(true.B)
      d.io.writeAccepted.bits.firstLine.expect((address >> 6).U)
      d.io.writeAccepted.bits.lastLine.expect((address >> 6).U)
      d.clock.step()
      d.io.up.aw.valid.poke(false.B)
      d.io.writeAccepted.valid.expect(false.B)
      val slot = d.io.activeWrites.indexWhere(_.valid.peek().litToBoolean)
      assert(slot >= 0)
      d.io.activeWrites(slot).bits.firstLine.expect((address >> 6).U)
      d.io.activeWrites(slot).bits.lastLine.expect((address >> 6).U)
      driveW(d, 0, last = true, hint = false)
      d.io.up.w.bits.strb.poke((BigInt(1) << 31).U)
      d.io.up.w.valid.poke(true.B)
      d.io.up.w.ready.expect(true.B)
      d.clock.step()
      d.io.up.w.valid.poke(false.B)
      returned(d, 5)
      await(d, "ordinary BVALID")(d.io.up.b.valid.peek().litToBoolean)
      d.clock.step(4)
      d.io.activeWrites(slot).valid.expect(true.B)
      takeB(d, 5)
      d.io.activeWrites.foreach(_.valid.expect(false.B))
      aw(d, 9, 0x80001000L, hint = true)
      d.io.activeWrites.foreach(_.valid.expect(false.B))
      w(d, 0, last = true, hint = true)
      takeB(d, 9)
    }
  }

  it should "reuse a sparse slot repeatedly while an older DDR response remains withheld" in {
    simulate(new PrefetchWriteIngress(2)) { d =>
      init(d)
      aw(d, 5, 0x80002000L, hint = false)
      w(d, 11, last = true, hint = false)
      for (generation <- 0 until 12) {
        aw(d, 9, BigInt(0x80003000L + generation * 64), hint = true)
        w(d, 0, last = true, hint = true)
        d.io.up.aw.ready.expect(false.B)
        takeB(d, 9)
        d.io.up.aw.ready.expect(true.B)
        assert(d.io.activeWrites.count(_.valid.peek().litToBoolean) == 1)
      }
      aw(d, 6, 0x80004000L, hint = false)
      w(d, 22, last = true, hint = false)
      returned(d, 6)
      takeB(d, 6)
      returned(d, 5)
      takeB(d, 5)
      d.io.activeWrites.foreach(_.valid.expect(false.B))
    }
  }

  it should "reject malformed hint envelopes without leaking AW W or hint side effects" in {
    simulate(new PrefetchWriteIngress(4)) { d =>
      init(d)
      val cases = Seq(
        (0x80001000L, 1, 5, 1, false),
        (0x80001000L, 0, 4, 1, false),
        (0x80001000L, 0, 5, 0, false),
        (0x80001020L, 0, 5, 1, false),
        (0x80001000L, 0, 5, 1, true)
      )
      for ((address, len, size, burst, nonzeroStrobe) <- cases) {
        d.io.down.aw.ready.poke(false.B)
        d.io.down.w.ready.poke(false.B)
        aw(d, 9, BigInt(address), hint = true, len = len, size = size, burst = burst)
        d.io.down.aw.valid.expect(false.B)
        for (beat <- 0 to len) {
          driveW(d, 0, last = beat == len, hint = !nonzeroStrobe)
          d.io.up.w.valid.poke(true.B)
          d.io.up.w.ready.expect(true.B)
          d.io.down.aw.valid.expect(false.B)
          d.io.down.w.valid.expect(false.B)
          d.io.hint.valid.expect(false.B)
          d.io.writeAccepted.valid.expect(false.B)
          d.io.activeWrites.foreach(_.valid.expect(false.B))
          d.clock.step()
        }
        d.io.up.w.valid.poke(false.B)
        takeB(d, 9, resp = 2)
        d.io.down.aw.ready.poke(true.B)
        d.io.down.w.ready.poke(true.B)
        aw(d, 5, 0x80002000L, hint = false)
        w(d, 77, last = true, hint = false)
        returned(d, 5)
        takeB(d, 5)
      }
    }
  }

  it should "assert on an AWLEN WLAST mismatch instead of silently accepting a malformed hint" in {
    val failure = intercept[AssertionFailed] {
      simulate(new PrefetchWriteIngress(4)) { d =>
        init(d)
        aw(d, 9, 0x80001000L, hint = true)
        driveW(d, 0, last = false, hint = true)
        d.io.up.w.valid.poke(true.B)
        d.clock.step()
      }
    }
    assert(failure.simulatorOutput.contains("AWLEN/WLAST mismatch"))
  }

  it should "sustain consecutive transparent ordinary AW W and B handshakes" in {
    simulate(new PrefetchWriteIngress(16)) { d =>
      init(d)
      for (id <- 0 until 8) {
        driveAw(d, id, BigInt(0x80000000L + id * 64), hint = false)
        d.io.up.aw.valid.poke(true.B)
        d.io.up.aw.ready.expect(true.B)
        d.io.down.aw.valid.expect(true.B)
        d.io.down.aw.bits.id.expect(id.U)
        d.clock.step()
      }
      d.io.up.aw.valid.poke(false.B)
      d.io.down.aw.valid.expect(false.B)
      for (id <- 0 until 8) w(d, id + 10, last = true, hint = false)
      for (id <- (0 until 8).reverse) returned(d, id, resp = id % 3, user = id % 2)
      for (id <- (0 until 8).reverse) takeB(d, id, resp = id % 3, user = id % 2)
      d.io.activeWrites.foreach(_.valid.expect(false.B))
    }
  }

  for (depth <- Seq(2, 4)) {
    it should s"reclaim sparse slots and preserve W and per-ID B order across queue wraps at depth $depth" in {
      simulate(new PrefetchWriteIngress(depth)) { d =>
        init(d)
        val random = new Random(0x5eedL + depth)
        val total = 48
        def isHint(n: Int): Boolean = n % 3 == 1
        def id(n: Int): Int = n % 4
        def len(n: Int): Int = if (!isHint(n) && n % 2 == 0) 1 else 0
        def address(n: Int): BigInt = BigInt(0x80000000L) + n * 128
        def data(n: Int, beat: Int): Int = n * 100 + beat + 1
        def response(n: Int): Int = if (isHint(n)) 0 else n % 3
        def user(n: Int): Int = if (isHint(n)) 0 else n % 2
        val accepted = mutable.Set.empty[Int]
        val pending = Array.fill(4)(mutable.Queue.empty[Int])
        val awSeen = mutable.Set.empty[Int]
        val wDone = mutable.Set.empty[Int]
        val bSent = mutable.Set.empty[Int]
        val normalOrder = (0 until total).filterNot(isHint)
        var awNext = 0
        var downAwNext = 0
        var wNext = 0
        var beat = 0
        var retired = 0
        var hints = 0
        var heldDownB: Option[Int] = None
        var stalledAw: Option[Seq[BigInt]] = None
        var stalledW: Option[Seq[BigInt]] = None
        var stalledB: Option[Seq[BigInt]] = None
        var cycle = 0
        while (retired < total && cycle < 2000) {
          if (awNext < total) driveAw(d, id(awNext), address(awNext), isHint(awNext), len(awNext))
          d.io.up.aw.valid.poke((awNext < total).B)
          if (wNext < total) driveW(d, data(wNext, beat), last = beat == len(wNext), hint = isHint(wNext))
          d.io.up.w.valid.poke((wNext < total).B)
          d.io.down.aw.ready.poke((random.nextInt(4) != 0).B)
          d.io.down.w.ready.poke((random.nextInt(3) != 0).B)
          d.io.up.b.ready.poke((random.nextInt(3) != 0).B)
          if (heldDownB.isEmpty) {
            heldDownB = normalOrder.reverse.find { n =>
              awSeen(n) && wDone(n) && !bSent(n) &&
                !normalOrder.exists(m => m < n && id(m) == id(n) && !bSent(m))
            }
          }
          d.io.down.b.valid.poke(heldDownB.nonEmpty.B)
          heldDownB.foreach { n =>
            d.io.down.b.bits.id.poke(id(n).U)
            d.io.down.b.bits.resp.poke(response(n).U)
            d.io.down.b.bits.user.poke(user(n).U)
          }

          val awValid = d.io.down.aw.valid.peek().litToBoolean
          val wValid = d.io.down.w.valid.peek().litToBoolean
          val bValid = d.io.up.b.valid.peek().litToBoolean
          val awPayload = Seq(d.io.down.aw.bits.id, d.io.down.aw.bits.addr, d.io.down.aw.bits.len,
            d.io.down.aw.bits.size, d.io.down.aw.bits.burst, d.io.down.aw.bits.user, d.io.down.aw.bits.qos)
            .map(_.peek().litValue)
          val wPayload = Seq(d.io.down.w.bits.data.peek().litValue, d.io.down.w.bits.strb.peek().litValue,
            d.io.down.w.bits.last.peek().litValue, d.io.down.w.bits.user.peek().litValue)
          val bPayload = Seq(d.io.up.b.bits.id, d.io.up.b.bits.resp, d.io.up.b.bits.user).map(_.peek().litValue)
          stalledAw.foreach(old => { assert(awValid); assert(awPayload == old) })
          stalledW.foreach(old => { assert(wValid); assert(wPayload == old) })
          stalledB.foreach(old => { assert(bValid); assert(bPayload == old) })
          stalledAw = if (awValid && !d.io.down.aw.ready.peek().litToBoolean) Some(awPayload) else None
          stalledW = if (wValid && !d.io.down.w.ready.peek().litToBoolean) Some(wPayload) else None
          stalledB = if (bValid && !d.io.up.b.ready.peek().litToBoolean) Some(bPayload) else None

          val active = d.io.activeWrites.filter(_.valid.peek().litToBoolean).map { range =>
            (range.bits.firstLine.peek().litValue, range.bits.lastLine.peek().litValue)
          }.toSeq
          val expectedActive = accepted.filterNot(isHint).toSeq.map { n =>
            (address(n) >> 6, (address(n) + (len(n) + 1) * 32 - 1) >> 6)
          }
          assert(active.size == expectedActive.size && active.toSet == expectedActive.toSet)
          val upAwFire = awNext < total && d.io.up.aw.ready.peek().litToBoolean
          d.io.writeAccepted.valid.expect((upAwFire && !isHint(awNext)).B)
          if (upAwFire) {
            if (!isHint(awNext)) {
              d.io.writeAccepted.bits.firstLine.expect((address(awNext) >> 6).U)
              d.io.writeAccepted.bits.lastLine.expect(((address(awNext) + (len(awNext) + 1) * 32 - 1) >> 6).U)
            }
            accepted += awNext
            pending(id(awNext)).enqueue(awNext)
            awNext += 1
          }
          if (awValid) {
            assert(downAwNext < normalOrder.size)
            val n = normalOrder(downAwNext)
            assert(awPayload == Seq(BigInt(id(n)), address(n), BigInt(len(n)), BigInt(5), BigInt(1),
              BigInt(0), BigInt(id(n) & 15)))
            if (d.io.down.aw.ready.peek().litToBoolean) { awSeen += n; downAwNext += 1 }
          }
          val upWFire = wNext < total && d.io.up.w.ready.peek().litToBoolean
          if (wValid) {
            assert(wNext < total && !isHint(wNext))
            assert(wPayload == Seq(BigInt(data(wNext, beat)), fullStrobe,
              BigInt(if (beat == len(wNext)) 1 else 0), BigInt(data(wNext, beat) & 1)))
          }
          d.io.hint.valid.expect((upWFire && isHint(wNext) && beat == len(wNext)).B)
          if (upWFire) {
            assert(accepted(wNext) || (wNext == awNext && d.io.up.aw.valid.peek().litToBoolean))
            if (isHint(wNext)) {
              d.io.down.w.valid.expect(false.B)
              d.io.hint.bits.expect(address(wNext).U)
              hints += 1
            }
            else { d.io.down.w.valid.expect(true.B); d.io.down.w.ready.expect(true.B) }
            if (beat == len(wNext)) { wDone += wNext; wNext += 1; beat = 0 }
            else beat += 1
          }
          if (heldDownB.nonEmpty && d.io.down.b.ready.peek().litToBoolean) {
            bSent += heldDownB.get
            heldDownB = None
          }
          if (bValid) {
            val bid = bPayload.head.toInt
            assert(pending(bid).nonEmpty)
            val n = pending(bid).front
            assert(wDone(n) && (isHint(n) || bSent(n) || heldDownB.contains(n)))
            assert(bPayload == Seq(BigInt(id(n)), BigInt(response(n)), BigInt(user(n))))
            if (d.io.up.b.ready.peek().litToBoolean) {
              pending(bid).dequeue()
              accepted -= n
              retired += 1
            }
          }
          d.clock.step()
          cycle += 1
        }
        assert(retired == total, s"Only $retired/$total responses retired after $cycle cycles")
        assert(hints == (0 until total).count(isHint))
        assert(downAwNext == normalOrder.size)
        d.io.up.aw.valid.poke(false.B)
        d.io.up.w.valid.poke(false.B)
        d.io.down.b.valid.poke(false.B)
        d.clock.step(2)
        d.io.activeWrites.foreach(_.valid.expect(false.B))
        d.io.down.aw.valid.expect(false.B)
        d.io.down.w.valid.expect(false.B)
        d.io.up.b.valid.expect(false.B)
      }
    }
  }
}
