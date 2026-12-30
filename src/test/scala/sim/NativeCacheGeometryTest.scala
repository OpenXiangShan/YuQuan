package OpenMc.sim

import org.scalatest.flatspec.AnyFlatSpec

class NativeCacheGeometryTest extends AnyFlatSpec {
  behavior of "production native-cache geometry"
  it should "provide two 1 MiB four-way channel caches without allocating separate resident prefetch data" in {
    val p = new OpenMc.CacheConst {}
    assert(p.TotalSize == 1024 * 1024)
    assert(2L * p.BankSets * p.Ways * p.LineSize == 2L * 1024 * 1024)
    assert(p.Ways == 4 && p.Banks == 1 && p.BankSets == 4096)
    assert(p.SetBits == 12 && p.OffsetBits == 6)
  }
}
