#include "dfi/ddr4_model.h"
#include "dfi/virtual_ram.h"

#include <array>
#include <cstdint>
#include <cstdlib>
#include <iostream>
#include <stdexcept>

namespace {

struct backend {
    std::array<uint32_t, 16> words{};
    uint64_t last_offset = 0U;
    uint32_t last_mask = 0U;
    uint64_t read_calls = 0U;
    uint64_t write_calls = 0U;
};

bool read(void* context, uint64_t offset, uint32_t* data) {
    auto& memory = *static_cast<backend*>(context);
    memory.last_offset = offset;
    ++memory.read_calls;
    for (size_t i = 0U; i < 8U; ++i) {
        data[i] = memory.words[offset / sizeof(uint32_t) + i];
    }
    return true;
}

bool write(void* context, uint64_t offset, const uint32_t* data, uint32_t mask) {
    auto& memory = *static_cast<backend*>(context);
    memory.last_offset = offset;
    memory.last_mask = mask;
    ++memory.write_calls;
    for (size_t i = 0U; i < 8U; ++i) {
        memory.words[offset / sizeof(uint32_t) + i] = data[i];
    }
    return true;
}

void check(bool condition, const char* message) {
    if (!condition) {
        throw std::runtime_error(message);
    }
}

}  // namespace

int main() {
    try {
        constexpr uint64_t base = 0x80000000ULL;
        backend memory;
        dfi::virtual_ram ram(64U);
        check(!ram.ready(), "unbound RAM is ready");
        check(!ram.bind_external(base + 1U, 64U, &memory, read, write),
              "unaligned base was accepted by virtual_ram");
        check(!ram.bind_external(base, 16U, &memory, read, write),
              "sub-beat size was accepted by virtual_ram");
        check(ram.bind_external(base, 64U, &memory, read, write), "bind failed");

        std::array<uint32_t, 8> input{};
        for (size_t i = 0U; i < input.size(); ++i) {
            input[i] = 0x100U + static_cast<uint32_t>(i);
        }
        check(ram.write_beat(base + 32U, input.data(), 0x55aa55aaU), "write failed");
        check(memory.last_offset == 32U, "write offset mismatch");
        check(memory.last_mask == 0x55aa55aaU, "write mask mismatch");

        std::array<uint32_t, 8> output{};
        check(ram.read_beat(base + 32U, output.data()), "read failed");
        check(output == input, "read data mismatch");
        check(!ram.read_beat(base + 33U, output.data()), "out-of-range beat was accepted");
        check(!ram.write_beat(base - 1U, input.data(), ~0U), "below-base write was accepted");

        // Verify ddr4_model binds valid windows, clamps sparse oversized RAM
        // (such as XiangShan's default 8190 GiB mmap) to the 30 GiB mapped window
        // at PMEM_BASE=0x80000000, and rejects out-of-range/unaligned/sub-beat binds.
        unsetenv("MC_ADDRESS_MAPPING");
        unsetenv("MC_DFI_RAM_SIZE");
        {
            dfi::ddr4_model model;
            check(model.bind_memory_backend(base, 8ULL << 30U, &memory, read, write),
                  "8 GiB window at 0x80000000 was rejected");
            check(model.bind_memory_backend(base, 30ULL << 30U, &memory, read, write),
                  "30 GiB window at 0x80000000 was rejected");
            check(model.bind_memory_backend(base, 32ULL << 30U, &memory, read, write),
                  "sparse 32 GiB window at 0x80000000 should clamp to 30 GiB");
            check(!model.bind_memory_backend(base + 16U, 64U, &memory, read, write),
                  "unaligned base address was accepted by ddr4_model");
            check(!model.bind_memory_backend(32ULL << 30U, 64U, &memory, read, write),
                  "base address at mapped limit 32 GiB was accepted");
            check(!model.bind_memory_backend(base, 0U, &memory, read, write),
                  "zero-sized RAM window was accepted");
            check(!model.bind_memory_backend(base, 16U, &memory, read, write),
                  "sub-beat RAM window was accepted");
        }

        // Verify clamping actually enforces the reduced upper bound on read/write callbacks:
        // limit = base + 32 B, requested = 64 B -> clamped to 32 B (beat 0 passes, beat 1 fails).
        {
            setenv("MC_DFI_RAM_SIZE", "0x80000020", 1);
            backend clamped_mem;
            dfi::ddr4_model model;
            model.set_channel(0U);
            check(model.bind_memory_backend(base, 64U, &clamped_mem, read, write),
                  "32 B clamped window at 0x80000000 should succeed");

            const dfi::ddr4_model::data_beat beat_in = {1U, 2U, 3U, 4U, 5U, 6U, 7U, 8U};
            dfi::ddr4_model::data_beat beat_out{};
            check(model.commit_write_at_row(0U, 0U, 0x1000U, 0U, beat_in, ~0U),
                  "in-bounds beat 0 write failed");
            check(clamped_mem.write_calls == 1U && clamped_mem.last_offset == 0U,
                  "beat 0 write callback mismatch");
            check(!model.commit_write_at_row(0U, 0U, 0x1000U, 1U, beat_in, ~0U),
                  "out-of-bounds clamped beat 1 write was accepted");
            check(clamped_mem.write_calls == 1U,
                  "beat 1 write should not invoke backend callback");

            check(model.query_read_at_row(0U, 0U, 0x1000U, 0U, beat_out),
                  "in-bounds beat 0 read failed");
            check(clamped_mem.read_calls == 1U && beat_out == beat_in,
                  "beat 0 read data mismatch");
            check(!model.query_read_at_row(0U, 0U, 0x1000U, 1U, beat_out),
                  "out-of-bounds clamped beat 1 read was accepted");
            check(clamped_mem.read_calls == 1U,
                  "beat 1 read should not invoke backend callback");
        }

        // Verify a clamped window smaller than one 32 B beat (16 B) is rejected at bind time.
        {
            setenv("MC_DFI_RAM_SIZE", "0x80000010", 1);
            dfi::ddr4_model model;
            check(!model.bind_memory_backend(base, 64U, &memory, read, write),
                  "16 B clamped window (< 32 B beat) was accepted");
        }

        // Verify MC_DFI_RAM_SIZE larger than the address mapping's representable width (64G vs
        // 35-bit/32 GiB MAP3 and 34-bit/16 GiB single-rank) is still capped by address_space_bytes.
        {
            setenv("MC_DFI_RAM_SIZE", "64G", 1);
            unsetenv("MC_ADDRESS_MAPPING");
            dfi::ddr4_model dual_rank_model;
            check(!dual_rank_model.bind_memory_backend(32ULL << 30U, 64U, &memory, read, write),
                  "base=32 GiB was accepted under MC_DFI_RAM_SIZE=64G on 32 GiB MAP3");
            check(dual_rank_model.bind_memory_backend(base, 32ULL << 30U, &memory, read, write),
                  "32 GiB request at 0x80000000 under MC_DFI_RAM_SIZE=64G should clamp to 30 GiB");

            setenv("MC_ADDRESS_MAPPING", "config/address_mapping_yuquan_dual.ini", 1);
            dfi::ddr4_model single_rank_model;
            check(!single_rank_model.bind_memory_backend(16ULL << 30U, 64U, &memory, read, write),
                  "base=16 GiB was accepted under MC_DFI_RAM_SIZE=64G on 16 GiB single-rank");
            unsetenv("MC_ADDRESS_MAPPING");
            unsetenv("MC_DFI_RAM_SIZE");
        }

        std::cout << "virtual_ram_test: PASS\n";
        return 0;
    } catch (const std::exception& error) {
        std::cerr << "virtual_ram_test: FAIL: " << error.what() << '\n';
        return 1;
    }
}
