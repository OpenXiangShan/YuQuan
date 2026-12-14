#include "dfi/address_mapping.h"

#include <array>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <iostream>
#include <random>
#include <stdexcept>
#include <string>
#include <unistd.h>

namespace {

using dfi::address_mapping_config;
using dfi::dfi_address;

struct temp_file_guard {
    std::string path;
    ~temp_file_guard() {
        if (!path.empty()) {
            std::remove(path.c_str());
        }
    }
};

std::string temp_mapping_path(const std::string& name) {
    return "/tmp/yuquan_address_mapping_" + name + "_" + std::to_string(getpid()) + ".ini";
}

uint64_t field_value(uint8_t source, const dfi_address& address) {
    switch (source) {
        case 0U: return address.channel & 0x1U;
        case 1U: return address.rank & 0x1U;
        case 2U: return address.row & 0x3ffffU;
        case 3U: return (address.col >> 3U) & 0x7fU;
        case 4U: return address.bank & 0x3U;
        case 5U: return (address.bank >> 2U) & 0x3U;
        default: throw std::runtime_error("invalid mapping source");
    }
}

uint64_t reference_address(const address_mapping_config& config, const dfi_address& address) {
    uint64_t packed = 0U;
    for (uint8_t i = 0U; i < config.op_count; ++i) {
        const auto& op = config.ops[i];
        packed <<= op.mask == 0x1U ? 1U : static_cast<uint8_t>(__builtin_popcountll(op.mask));
        packed |= (field_value(op.source, address) >> op.source_shift) & op.mask;
    }
    return (packed << 6U) | ((address.col & 0x1U) << 5U);
}

void check(bool condition, const std::string& message) {
    if (!condition) {
        throw std::runtime_error(message);
    }
}

address_mapping_config load(const std::string& path, uint64_t default_ram_size = 32ULL << 30U) {
    setenv("MC_ADDRESS_MAPPING", path.c_str(), 1);
    unsetenv("MC_DFI_RAM_SIZE");
    return dfi::load_address_mapping_config(default_ram_size);
}

void test_mapping(const std::string& path, uint64_t expected_ram_size) {
    const address_mapping_config config = load(path, expected_ram_size);
    check(config.ram_size_bytes == expected_ram_size, path + ": wrong RAM size");

    std::mt19937_64 random(0x4d4353494dULL);
    for (uint32_t i = 0U; i < 100000U; ++i) {
        const dfi_address address{
            static_cast<uint8_t>(random()),
            static_cast<uint8_t>(random()),
            static_cast<uint8_t>(random()),
            static_cast<uint32_t>(random()),
            static_cast<uint32_t>(random()),
        };
        const uint64_t actual = dfi::compose_mapped_byte_address(config, address);
        const uint64_t expected = reference_address(config, address);
        check(actual == expected, path + ": random differential mismatch");
    }

    const dfi_address first{0U, 0U, 0U, 0U, 0U};
    dfi_address second = first;
    second.col = 1U;
    check(dfi::compose_mapped_byte_address(config, second) -
              dfi::compose_mapped_byte_address(config, first) ==
              32U,
          path + ": DFI beat offset is not 32 bytes");
}

void write_file(const std::string& path, const std::string& contents) {
    std::ofstream file(path);
    file << contents;
    check(file.good(), "failed to write temporary mapping");
}

void expect_failure(const std::string& name, const std::string& contents) {
    temp_file_guard guard{temp_mapping_path(name)};
    write_file(guard.path, contents);
    bool failed = false;
    try {
        static_cast<void>(load(guard.path));
    } catch (const std::exception&) {
        failed = true;
    }
    check(failed, name + ": invalid mapping was accepted");
}

void test_dual_rank_map3_golden(const address_mapping_config& config, const std::string& label) {
    // MAP3 dual-rank external byte-address layout:
    //   bit 5       -> 32B DFI beat (col[0])
    //   bit 6       -> channel[0]
    //   bits 8:7    -> bg[1:0]      (dfi_address.bank[3:2])
    //   bits 15:9   -> col[6:0]     (dfi_address.col[9:3])
    //   bits 17:16  -> bank[1:0]    (dfi_address.bank[1:0])
    //   bit 18      -> rank[0]
    //   bits 34:19  -> row[15:0]
    // Under XiangShan PMEM_BASE = 0x80000000 (bit 31 = 1), row = 0x1000.
    const dfi_address base{0U, 0U, 0U, 0x1000U, 0U};
    check(dfi::compose_mapped_byte_address(config, base) == 0x80000000ULL,
          label + ": rank0/ch0 row=0x1000 must map to 0x80000000");

    const dfi_address beat1{0U, 0U, 0U, 0x1000U, 1U};
    check(dfi::compose_mapped_byte_address(config, beat1) == 0x80000020ULL,
          label + ": beat1 stride must be 0x20");

    const dfi_address ch1{1U, 0U, 0U, 0x1000U, 0U};
    check(dfi::compose_mapped_byte_address(config, ch1) == 0x80000040ULL,
          label + ": channel1 stride must be 0x40 (bit 6)");

    const dfi_address bg1{0U, 0U, 0x4U, 0x1000U, 0U};
    check(dfi::compose_mapped_byte_address(config, bg1) == 0x80000080ULL,
          label + ": bg1 stride must be 0x80 (bit 7)");

    const dfi_address col1{0U, 0U, 0U, 0x1000U, 8U};
    check(dfi::compose_mapped_byte_address(config, col1) == 0x80000200ULL,
          label + ": col[9:3]=1 stride must be 0x200 (bit 9)");

    const dfi_address bank1{0U, 0U, 0x1U, 0x1000U, 0U};
    check(dfi::compose_mapped_byte_address(config, bank1) == 0x80010000ULL,
          label + ": bank1 stride must be 0x10000 (bit 16)");

    const dfi_address rank1{0U, 1U, 0U, 0x1000U, 0U};
    check(dfi::compose_mapped_byte_address(config, rank1) == 0x80040000ULL,
          label + ": rank1 stride must be 0x40000 (bit 18)");
}

}  // namespace

int main() {
    try {
        test_mapping("config/address_mapping_yuquan_dual_rank.ini", 32ULL << 30U);
        test_dual_rank_map3_golden(load("config/address_mapping_yuquan_dual_rank.ini", 32ULL << 30U),
                                   "address_mapping_yuquan_dual_rank.ini");

        test_mapping("config/address_mapping_yuquan_dual.ini", 16ULL << 30U);
        const address_mapping_config dual_cfg = load("config/address_mapping_yuquan_dual.ini", 16ULL << 30U);
        check(dfi::compose_mapped_byte_address(dual_cfg, dfi_address{0U, 0U, 0U, 0x1000U, 0U}) ==
                  0x40000000ULL,
              "address_mapping_yuquan_dual.ini: single-rank row=0x1000 mismatch");
        check(dfi::compose_mapped_byte_address(dual_cfg, dfi_address{0U, 1U, 0U, 0x1000U, 0U}) ==
                  0x40000000ULL,
              "address_mapping_yuquan_dual.ini: single-rank should ignore rank bit");

        // Verify default (unset MC_ADDRESS_MAPPING) loads address_mapping_yuquan_dual_rank.ini.
        unsetenv("MC_ADDRESS_MAPPING");
        unsetenv("MC_DFI_RAM_SIZE");
        const address_mapping_config default_cfg = dfi::load_address_mapping_config(32ULL << 30U);
        check(default_cfg.ram_size_bytes == (32ULL << 30U), "default mapping RAM size mismatch");
        check(default_cfg.op_count == 6U, "default mapping op_count mismatch");
        test_dual_rank_map3_golden(default_cfg, "default mapping");

        {
            temp_file_guard split_guard{temp_mapping_path("split")};
            write_file(split_guard.path,
                       "[ram]\nsize = 32G\n[address]\n"
                       "order = row[17:11], bank[1:0], row[10:0], col[6:0], bg[1:0]\n");
            test_mapping(split_guard.path, 32ULL << 30U);
        }

        setenv("MC_ADDRESS_MAPPING", "config/address_mapping_yuquan_dual_rank.ini", 1);
        setenv("MC_DFI_RAM_SIZE", "8G", 1);
        check(dfi::load_address_mapping_config(32ULL << 30U).ram_size_bytes == (8ULL << 30U),
              "MC_DFI_RAM_SIZE did not override the INI size");
        unsetenv("MC_DFI_RAM_SIZE");

        expect_failure("unknown_field",
                       "[ram]\nsize = 16G\n[address]\norder = row[15:0], typo[0]\n");
        expect_failure("overlap",
                       "[ram]\nsize = 16G\n[address]\norder = row[15:0], row[0]\n");
        expect_failure("bad_range",
                       "[ram]\nsize = 16G\n[address]\norder = bank[2:0]\n");
        expect_failure("duplicate",
                       "[address]\norder = row[15:0]\norder = bank[1:0]\n");
        expect_failure("missing_order", "[ram]\nsize = 16G\n");

        setenv("MC_ADDRESS_MAPPING", temp_mapping_path("missing").c_str(), 1);
        bool missing_failed = false;
        try {
            static_cast<void>(dfi::load_address_mapping_config(32ULL << 30U));
        } catch (const std::exception&) {
            missing_failed = true;
        }
        check(missing_failed, "explicit missing file was accepted");
        std::cout << "address_mapping_test: PASS\n";
        return 0;
    } catch (const std::exception& error) {
        std::cerr << "address_mapping_test: FAIL: " << error.what() << '\n';
        return 1;
    }
}
