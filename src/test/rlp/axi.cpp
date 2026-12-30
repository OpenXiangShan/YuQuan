#include "Vosmc_axi_read.h"
#include <cstdio>

int main() {
    Vosmc_axi_read m;
    int in = 0, out = 0;
    for (int t = 0; t < 100; ++t) {
        m.reset = t < 2;
        m.io_apb_config_done = !m.reset;
        m.io_axi_ario_arvalid = !m.reset && in < 16;
        m.io_axi_ario_araddr = in * 64;
        m.io_axi_ario_arlen = 1; m.io_axi_ario_arsize = 5;
        m.io_axi_ario_arburst = 1; m.io_axi_ario_arid = in;
        m.io_axi_ario_arqos = in & 15;
        m.io_ui_ario_ready = t > 8 && t % 4 != 0;
        m.clock = 0; m.eval();
        if (m.io_axi_ario_arvalid && m.io_axi_ario_arready) ++in;
        if (!m.reset && m.io_ui_ario_ready && m.io_ui_ario_valid) {
            if (out >= in || m.io_ui_ario_bits_addr != 64 * out ||
                m.io_ui_ario_bits_pri != (ENABLED && out < 4 ? out : 0)) {
                std::fprintf(stderr, "out=%d addr=%llu pri=%d\n", out,
                    (unsigned long long)m.io_ui_ario_bits_addr, m.io_ui_ario_bits_pri);
                return 1;
            }
            ++out;
        }
        m.clock = 1; m.eval();
    }
    if (in != 16 || out != 16) return 2;
    std::printf("PASS AXI enabled=%d ARQOS values=%d\n", ENABLED, out);
}
