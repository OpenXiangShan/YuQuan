#include "VCmdStation.h"
#include <cstdio>
#include <random>
#include <vector>
#include <cstdlib>

#ifndef TAGGED
#define TAGGED ENABLED
#endif

static VCmdStation s;
static int checks;
static void tick() {
    s.clock = 0; s.eval(); s.clock = 1; s.eval(); s.clock = 0; s.eval();
}
static void init(int row = 0) {
    s.io_grant = s.io_cmdIn_valid = s.io_cmdDetect_valid = 0;
    s.io_cmdOut_0_ready = 1;
    s.io_blockSwitch_0 = 0;
    s.io_openRowProbe_0_valid = row != 0; s.io_openRowProbe_0_bits = row;
    s.reset = 1; tick(); s.reset = 0;
}
static void add(int token, int row, int col, int qos) {
    s.io_grant = 0; s.io_cmdIn_valid = 1; s.io_cmdIn_bits_bank = 0;
    s.io_cmdIn_bits_row = row; s.io_cmdIn_bits_col = col;
    s.io_cmdIn_bits_token = token; s.io_cmdIn_bits_pri = TAGGED ? qos : 0;
    s.eval(); if (!s.io_cmdIn_ready || s.io_cmdOut_0_valid) std::abort();
    tick(); s.io_cmdIn_valid = 0;
}
static void pop(int baseline, int rlp, int expectedEvent = -1) {
    int want = ENABLED ? rlp : baseline;
    s.io_grant = 1; s.eval(); ++checks;
    if ((!s.io_cmdOut_0_ready || !ENABLED) && s.outcomes_0) std::abort();
    if (ENABLED && expectedEvent >= 0 && s.outcomes_0 != expectedEvent) std::abort();
    if (!s.io_cmdOut_0_valid || s.io_cmdOut_0_bits_token != want) {
        std::fprintf(stderr, "check %d: expected %d got %d valid %d\n", checks, want,
                     s.io_cmdOut_0_bits_token, s.io_cmdOut_0_valid); std::exit(1);
    }
    tick();
}
// Reference stores transactions in arrival order rather than physical slots.
struct Req { int id, bank, row, col, qos, skipped; };
static void differential() {
    std::mt19937 rng(525076);
    std::vector<Req> q;
    unsigned hist[10] = {};
    const CData *events[] = {&s.outcomes_0, &s.outcomes_1, &s.outcomes_2, &s.outcomes_3};
    const CData *contended[] = {&s.io_contended_0, &s.io_contended_1, &s.io_contended_2, &s.io_contended_3};
    const CData *switches[] = {&s.switchCandidates_0, &s.switchCandidates_1, &s.switchCandidates_2, &s.switchCandidates_3};
    CData *blocked[] = {&s.io_blockSwitch_0, &s.io_blockSwitch_1, &s.io_blockSwitch_2, &s.io_blockSwitch_3};
    int last[4] = {}, issued = 0, overrides = 0;
    init();
#define PORTS(field) {&s.io_cmdOut_0_##field, &s.io_cmdOut_1_##field, &s.io_cmdOut_2_##field, &s.io_cmdOut_3_##field}
    CData *ready[] = PORTS(ready), *valid[] = PORTS(valid), *token[] = PORTS(bits_token);
#undef PORTS
    CData *opened[] = {&s.io_openRowProbe_0_valid, &s.io_openRowProbe_1_valid,
                      &s.io_openRowProbe_2_valid, &s.io_openRowProbe_3_valid};
    SData *row[] = {&s.io_openRowProbe_0_bits, &s.io_openRowProbe_1_bits,
                    &s.io_openRowProbe_2_bits, &s.io_openRowProbe_3_bits};
    for (int t = 0; t < 20000; ++t) {
        s.io_grant = rng()%4 == 0;
        Req a{t%127, int(rng()%4), int(rng()%4), int(rng()%8), int(rng()%4), 0};
        s.io_cmdIn_valid = rng()%5 != 0;
        s.io_cmdIn_bits_token = a.id; s.io_cmdIn_bits_bank = a.bank;
        s.io_cmdIn_bits_row = a.row; s.io_cmdIn_bits_col = a.col;
        s.io_cmdIn_bits_pri = TAGGED ? a.qos : 0;
        for (int b=0; b<4; ++b) {
            *ready[b] = rng()%4 != 0; *opened[b] = rng()%2; *row[b] = t%3 ? last[b] : (last[b]+1)%4;
            *blocked[b] = (t+b)%11 == 0;
        }
        s.eval();
        if (s.io_VldentryNum != q.size() || s.io_cmdIn_ready != (q.size()<16)) std::abort();
        for (int b=0; b<4; ++b) {
            int base = -1;
            for (int i=0; i<int(q.size()); ++i) if(q[i].bank == b) {
                if (base < 0) base = i;
                if (q[i].row == last[b]) { base = i; break; }
            }
            if (*valid[b] != bool(s.io_grant && base>=0)) std::abort();
            if ((!ENABLED || !*valid[b] || !*ready[b]) && (*events[b] || *switches[b])) std::abort();
            int pending = 0;
            for (const auto &req : q) pending += req.bank == b;
            if (*contended[b] != bool(*valid[b] && *ready[b] && pending > 1)) std::abort();
            if (!*valid[b]) continue;
            const Req &p = q[base];
            int winner = base;
            auto count = [&](int r) { int n=0; for(auto &x:q) n += x.bank==b && x.row==r; return n; };
            const bool hit = *opened[b] && *row[b]==p.row;
            const bool switching = *opened[b] && !hit;
            const bool hold = switching && (*blocked[b] || count(*row[b]));
            bool protect = false;
            for (auto &x:q) if (x.bank==b && x.row==p.row && (x.qos==3 || x.skipped>=2)) protect=true;
            if (ENABLED && (p.qos==1 || p.qos==2) && p.skipped<2 &&
                !hold && (hit || !protect)) {
                for (int i=0; i<int(q.size()); ++i) {
                    auto &c = q[i];
                    if (c.bank!=b || c.qos!=3 || (c.row==p.row)!=hit) continue;
                    bool dep=false;
                    for(int k=0;k<i;++k) if(q[k].bank==b && q[k].row==c.row && q[k].col==c.col) dep=true;
                    if(dep) continue;
                    if(hit || count(c.row)+1>=count(p.row)) winner=i;
                    break;
                }
            }
            if (*token[b]!=q[winner].id) {
                std::fprintf(stderr,"cycle %d bank %d expected %d got %d\n",t,b,q[winner].id,*token[b]);
                std::exit(3);
            }
            if (*ready[b]) {
                unsigned event = *events[b];
                bool candidate = false;
                for (auto &c:q) if (c.bank==b && c.qos==3 && (c.row==p.row)==hit) candidate=true;
                candidate &= ENABLED && (p.qos==1 || p.qos==2);
                if (*switches[b] != (candidate && switching)) std::abort();
                if (event>=10 || bool(event)!=candidate || (event==1 || event==2 || event==8)!=(winner!=base)) std::abort();
                if (winner!=base && event!=(hit ? 1 : switching ? 8 : 2)) std::abort();
                ++hist[event];
                if (winner!=base) { ++q[base].skipped; ++overrides; }
                last[b]=q[winner].row; q.erase(q.begin()+winner); ++issued;
            }
        }
        if(s.io_cmdIn_ready && s.io_cmdIn_valid) q.push_back(a);
        tick();
    }
    std::printf("events same=%u closed=%u locality=%u dep=%u cap=%u conflict=%u open=%u switch=%u protected=%u\n",
                hist[1],hist[2],hist[3],hist[4],hist[5],hist[6],hist[7],hist[8],hist[9]);
    if (ENABLED && (!hist[1] || !hist[2] || !hist[8] || !hist[9])) std::abort();
    std::printf("PASS differential enabled=%d cycles=20000 issued=%d overrides=%d\n", ENABLED, issued, overrides);
}

// Synthetic SCG feedback: station admission strictly between dispatch and ACT.
static void lateObserver() {
    auto check = [](bool ok, int n) {
        if (!ok) { std::fprintf(stderr, "late observer check %d failed\n", n); std::exit(4); }
    };
    init(9); add(1,7,1,2); pop(1,1);
    add(2,8,2,3);
    s.io_readPulse_0_pre = 1; s.eval(); check(s.lateEvents_1 == ENABLED, 1);
    tick(); s.io_readPulse_0_pre = 0;
    add(3,8,3,3);
    s.io_readPulse_0_act = 1; s.eval();
    check(s.lateEvents_0 == ENABLED && s.lateEvents_2 == 4*ENABLED, 2);
    check(s.lateEvents_3 == ENABLED && s.lateEvents_4 == ENABLED && !s.lateEvents_5, 3);
    check(!s.lateEvents_6 && s.lateEvents_7 == 2*ENABLED && s.lateEvents_8 == 2*ENABLED, 4);
    check(s.lateEvents_9 == ENABLED && !s.lateEvents_10, 5);
    tick(); s.io_readPulse_0_act = 0; s.eval(); check(!s.lateEvents_9, 6);
    s.io_readPulse_0_rd = 1; pop(2,2); s.io_readPulse_0_rd = 0;
    s.io_grant = 0; tick();
    s.io_readPulse_0_rd = 1; s.eval();
    check(s.lateEvents_11 == 3*ENABLED && s.lateEvents_12 == ENABLED, 7);
    pop(3,3); s.eval(); check(!s.lateEvents_12, 8); s.io_readPulse_0_rd = 0;

    // A late same-row demand protects the PF target from retargeting.
    init(); add(1,7,1,2); pop(1,1); add(2,7,2,3); add(3,8,3,3);
    s.io_readPulse_0_act = 1; s.eval();
    check(s.lateEvents_5 == 2*ENABLED && s.lateEvents_6 == ENABLED && s.lateEvents_7 == ENABLED, 9);
    check(!s.lateEvents_8 && !s.lateEvents_9, 10);
    tick(); s.eval(); check(!s.lateEvents_0 && !s.lateEvents_5, 11); s.io_readPulse_0_act = 0;

    // An early demand (held back at dispatch) is not a late arrival.
    init(9); add(1,7,1,2); add(2,8,2,3); s.io_blockSwitch_0 = 1; pop(1,1);
    s.io_grant = 0; s.io_readPulse_0_act = 1; s.eval();
    check(s.lateEvents_10 == ENABLED && !s.lateEvents_9 && !s.lateEvents_7, 12);
    tick(); s.io_readPulse_0_act = 0;
    std::printf("PASS late observer enabled=%d checks=12\n", ENABLED);
}

int main() {
    lateObserver();
    init(7); add(1,7,1,2); add(2,7,2,3); add(3,7,3,3); add(4,7,4,3);
    s.io_cmdOut_0_ready = 0; for(int i=0;i<5;++i) pop(1,2);
    s.io_cmdOut_0_ready = 1; pop(1,2); pop(2,3); pop(3,1); pop(4,4);
    if (s.io_VldentryNum) return 2;
    add(5,7,1,1); add(6,7,2,3); pop(5,6); pop(6,5); // reuse
    init(7); add(1,7,1,2); add(2,8,2,3); pop(1,1); // never force PRE
    init(9); add(1,7,1,2); add(2,8,2,3); // original winner already misses
    s.io_cmdOut_0_ready = 0; pop(1,2); s.io_cmdOut_0_ready = 1; pop(1,2,8);
    init(9); add(1,7,1,2); add(2,8,2,3); s.io_blockSwitch_0 = 1; pop(1,1,7); // write hit or maintenance
    init(9); add(1,7,1,2); add(2,8,2,3); add(3,9,3,2); pop(1,1,7); // live read hit
    init(9); add(1,7,1,2); add(2,8,2,3); add(3,7,3,3); pop(1,1,9); // protected baseline
    init(9); add(1,7,1,2); add(2,7,2,2); add(3,7,3,2); add(4,8,4,3); pop(1,1,3); // locality
    init(9); add(1,7,1,2); add(2,8,2,3); add(3,8,3,3); add(4,8,4,3);
    pop(1,2); pop(2,3); pop(3,4); // prevRow now prefers row 8
    // Distinct target rows leave the same prefetch as oldest after each bypass.
    init(9); add(1,7,1,2); add(2,8,2,3); add(3,10,3,3); add(4,11,4,3);
    pop(1,2,8); pop(2,3,8); pop(3,1,5); pop(4,4);
    init(7); add(1,7,1,2); add(2,7,1,3); pop(1,1); // same column
    init(7); add(1,7,1,0); add(2,7,2,3); pop(1,1); // unknown
    init(); add(1,7,1,2); add(2,7,2,2); add(3,8,3,3); pop(1,3);
    init(); add(1,7,1,2); add(2,7,2,2); add(3,7,3,2); add(4,8,4,3); pop(1,1);
    init(); add(1,7,1,2); add(2,8,2,3); add(3,7,3,3); pop(1,1);
    init(7); add(1,7,1,2); add(2,7,2,3); s.io_cmdDetect_valid = 1;
    s.io_cmdDetect_bits_bank = 0; s.io_cmdDetect_bits_row = 7; s.io_cmdDetect_bits_col = 1;
    pop(1,1);
    std::printf("PASS enabled=%d checks=%d\n", ENABLED, checks);
    differential();
}
