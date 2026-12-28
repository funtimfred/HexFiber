// npu_unlock.c - starter NPU/cDSP unlocker + prober for Retroid Pocket 6 (SM8550 "kalama", Hexagon v73)
// Build: see Makefile (NDK, aarch64, -ldl). No NDK headers needed: talks to libcdsprpc.so via dlsym.
//
// Request ids / structs mirror qualcomm/fastrpc inc/remote.h (BSD-3). They are ABI, don't reorder.

#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <glob.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#define CDSP_DOMAIN_ID 3

/* --- session control req ids (enum session_control_req_id) --- */
#define S_REQ_CONTROL_UNSIGNED_MODULE 2
#define S_REQ_REMOTE_PROCESS_TYPE    10

/* --- handle control req ids (enum handle_control_req_id) --- */
#define H_REQ_GET_DSP_INFO 2

/* --- enum remote_dsp_attributes --- */
enum dsp_attr {
    ATTR_DOMAIN_SUPPORT = 0,
    ATTR_UNSIGNED_PD_SUPPORT,
    ATTR_HVX_SUPPORT_64B,
    ATTR_HVX_SUPPORT_128B,
    ATTR_VTCM_PAGE,
    ATTR_VTCM_COUNT,
    ATTR_ARCH_VER,
    ATTR_HMX_SUPPORT_DEPTH,
    ATTR_HMX_SUPPORT_SPATIAL,
    ATTR_ASYNC_FASTRPC_SUPPORT,
    ATTR_STATUS_NOTIFICATION_SUPPORT,
    ATTR_MCID_MULTICAST,
    ATTR_DSP_IMAGE_CONFIG = 14,
};

struct unsigned_module_req { int domain; int enable; };
struct process_type_req    { int domain; int process_type; };
struct dsp_capability      { uint32_t domain; uint32_t attribute_ID; uint32_t capability; };

typedef int (*fn_session_control)(uint32_t req, void *data, uint32_t datalen);
typedef int (*fn_handle_control)(uint32_t req, void *data, uint32_t datalen);
typedef int (*fn_handle64_open)(const char *name, uint64_t *ph);
typedef int (*fn_handle64_close)(uint64_t h);

static void *g_lib;
static fn_session_control p_session_control;
static fn_handle_control  p_handle_control;
static fn_handle64_open   p_handle64_open;
static fn_handle64_close  p_handle64_close;
static const char *g_libpath = "?";

static const char *ret_str(int r, char *buf, size_t n) {
    if (r == 0) { snprintf(buf, n, "0 (ok)"); return buf; }
    if (r < 0 && -r < 4096) snprintf(buf, n, "%d (%s)", r, strerror(-r));
    else if (r > 0 && r < 4096) snprintf(buf, n, "%d (errno %s)", r, strerror(r));
    else snprintf(buf, n, "0x%08x", (unsigned)r);
    return buf;
}

static int load_lib(void) {
    const char *cands[] = { "libcdsprpc.so", "/vendor/lib64/libcdsprpc.so", "/vendor/lib/libcdsprpc.so", NULL };
    for (int i = 0; cands[i] && !g_lib; i++) {
        g_lib = dlopen(cands[i], RTLD_NOW | RTLD_GLOBAL);
        if (g_lib) g_libpath = cands[i];
    }
    if (!g_lib) {
        glob_t g; memset(&g, 0, sizeof g);
        static const char *pats[] = { "/vendor/lib64/libcdsprpc*.so*", "/vendor/lib/libcdsprpc*.so*", NULL };
        for (int i = 0; pats[i] && !g_lib; i++) {
            if (glob(pats[i], 0, NULL, &g) == 0) {
                for (size_t k = 0; k < g.gl_pathc && !g_lib; k++) {
                    g_lib = dlopen(g.gl_pathv[k], RTLD_NOW | RTLD_GLOBAL);
                    if (g_lib) g_libpath = g.gl_pathv[k];
                }
            }
            globfree(&g);
        }
    }
    if (!g_lib) { fprintf(stderr, "dlopen libcdsprpc.so: %s\n", dlerror()); return -1; }
    p_session_control = (fn_session_control)dlsym(g_lib, "remote_session_control");
    p_handle_control  = (fn_handle_control) dlsym(g_lib, "remote_handle_control");
    p_handle64_open   = (fn_handle64_open)  dlsym(g_lib, "remote_handle64_open");
    p_handle64_close  = (fn_handle64_close) dlsym(g_lib, "remote_handle64_close");
    if (!p_session_control || !p_handle_control) {
        fprintf(stderr, "dlsym failed in %s: need remote_session_control + remote_handle_control\n", g_libpath);
        return -1;
    }
    return 0;
}

static int query_attr(uint32_t domain, uint32_t attr, uint32_t *out) {
    struct dsp_capability cap;
    memset(&cap, 0, sizeof cap);
    cap.domain = domain; cap.attribute_ID = attr; cap.capability = 0xdeadbeefu;
    int r = p_handle_control(H_REQ_GET_DSP_INFO, &cap, sizeof cap);
    *out = cap.capability;
    return r;
}

static const char *name_of(enum dsp_attr a) {
    switch (a) {
    case ATTR_DOMAIN_SUPPORT: return "DOMAIN_SUPPORT";
    case ATTR_UNSIGNED_PD_SUPPORT: return "UNSIGNED_PD_SUPPORT";
    case ATTR_HVX_SUPPORT_64B: return "HVX_SUPPORT_64B";
    case ATTR_HVX_SUPPORT_128B: return "HVX_SUPPORT_128B";
    case ATTR_VTCM_PAGE: return "VTCM_PAGE";
    case ATTR_VTCM_COUNT: return "VTCM_COUNT";
    case ATTR_ARCH_VER: return "ARCH_VER";
    case ATTR_HMX_SUPPORT_DEPTH: return "HMX_SUPPORT_DEPTH";
    case ATTR_HMX_SUPPORT_SPATIAL: return "HMX_SUPPORT_SPATIAL";
    case ATTR_ASYNC_FASTRPC_SUPPORT: return "ASYNC_FASTRPC_SUPPORT";
    case ATTR_STATUS_NOTIFICATION_SUPPORT: return "STATUS_NOTIFICATION_SUPPORT";
    case ATTR_MCID_MULTICAST: return "MCID_MULTICAST";
    case ATTR_DSP_IMAGE_CONFIG: return "DSP_IMAGE_CONFIG";
    default: return "?";
    }
}

static const char *image_cfg_str(uint32_t v) {
    switch (v) {
    case 1: return "compute (NSP/HTP)";
    case 2: return "compute-lite";
    case 3: return "audio";
    default: return "unknown";
    }
}

static void print_caps(uint32_t domain) {
    static const enum dsp_attr attrs[] = {
        ATTR_ARCH_VER, ATTR_DSP_IMAGE_CONFIG, ATTR_UNSIGNED_PD_SUPPORT,
        ATTR_HVX_SUPPORT_64B, ATTR_HVX_SUPPORT_128B,
        ATTR_VTCM_PAGE, ATTR_VTCM_COUNT,
        ATTR_HMX_SUPPORT_DEPTH, ATTR_HMX_SUPPORT_SPATIAL,
        ATTR_ASYNC_FASTRPC_SUPPORT, ATTR_STATUS_NOTIFICATION_SUPPORT,
    };
    char b[64];
    uint32_t page = 0, count = 0;
    for (size_t i = 0; i < sizeof attrs / sizeof attrs[0]; i++) {
        uint32_t v = 0;
        int r = query_attr(domain, attrs[i], &v);
        if (r != 0) { printf("    %-28s -> err %s\n", name_of(attrs[i]), ret_str(r, b, sizeof b)); continue; }
        if (attrs[i] == ATTR_VTCM_PAGE) page = v;
        if (attrs[i] == ATTR_VTCM_COUNT) count = v;
        if (attrs[i] == ATTR_DSP_IMAGE_CONFIG)
            printf("    %-28s = %u (%s)\n", name_of(attrs[i]), v, image_cfg_str(v));
        else if (attrs[i] == ATTR_ARCH_VER)
            printf("    %-28s = %u (Hexagon v%u)\n", name_of(attrs[i]), v, v);
        else
            printf("    %-28s = %u\n", name_of(attrs[i]), v);
    }
    if (page && count)
        printf("    %-28s ~ %u bytes\n", "VTCM_TOTAL", page * count);
}

static int cmd_probe(void) {
    printf("libcdsprpc       : %s\n", g_libpath);
    char b[64];
    for (uint32_t d = 0; d <= 4; d++) {
        uint32_t sup = 0;
        int r = query_attr(d, ATTR_DOMAIN_SUPPORT, &sup);
        printf("domain %u          : DOMAIN_SUPPORT -> %s%s\n", d, ret_str(r, b, sizeof b),
               (r == 0 && sup) ? " [UP]" : "");
        if (r == 0 && sup) print_caps(d);
    }
    return 0;
}

static int cmd_status(void) {
    struct process_type_req pt = { CDSP_DOMAIN_ID, -1 };
    char b[64];
    int r = p_session_control(S_REQ_REMOTE_PROCESS_TYPE, &pt, sizeof pt);
    printf("cDSP (domain %d) current PD : %s", CDSP_DOMAIN_ID, ret_str(r, b, sizeof b));
    if (r == 0) printf(" -> %s", pt.process_type == 0 ? "SIGNED" : pt.process_type == 1 ? "UNSIGNED" : "?");
    printf("\n");
    uint32_t up = 0, arch = 0, vtcm_p = 0, vtcm_c = 0;
    query_attr(CDSP_DOMAIN_ID, ATTR_UNSIGNED_PD_SUPPORT, &up);
    query_attr(CDSP_DOMAIN_ID, ATTR_ARCH_VER, &arch);
    query_attr(CDSP_DOMAIN_ID, ATTR_VTCM_PAGE, &vtcm_p);
    query_attr(CDSP_DOMAIN_ID, ATTR_VTCM_COUNT, &vtcm_c);
    printf("unsigned PD supported       : %s\n", up ? "yes" : "no");
    printf("arch_ver                    : %u (expect 73 on SM8550)\n", arch);
    printf("vtcm                        : %u x %u = %u bytes\n", vtcm_p, vtcm_c, vtcm_p * vtcm_c);
    return 0;
}

/* The actual "unlock": flip the cDSP into allowing unsigned modules (custom skels / QNN HTP). */
static int cmd_unlock(void) {
    struct unsigned_module_req req = { CDSP_DOMAIN_ID, 1 };
    struct timespec t0, t1;
    char b[64];
    clock_gettime(CLOCK_MONOTONIC, &t0);
    int r = p_session_control(S_REQ_CONTROL_UNSIGNED_MODULE, &req, sizeof req);
    clock_gettime(CLOCK_MONOTONIC, &t1);
    long us = (t1.tv_sec - t0.tv_sec) * 1000000L + (t1.tv_nsec - t0.tv_nsec) / 1000L;
    printf("unsigned_module(domain=%d, enable=1) -> %s  [%ld us]\n",
           CDSP_DOMAIN_ID, ret_str(r, b, sizeof b), us);
    if (r != 0) return 1;
    cmd_status();
    return 0;
}

static int cmd_open(const char *uri) {
    uint64_t h = 0;
    char b[64];
    int r = p_handle64_open(uri, &h);
    printf("remote_handle64_open(\"%s\") -> %s handle=0x%llx\n", uri,
           ret_str(r, b, sizeof b), (unsigned long long)h);
    if (r == 0 && p_handle64_close) p_handle64_close(h);
    return r == 0 ? 0 : 1;
}

static int cmd_dev(void) {
    glob_t g; memset(&g, 0, sizeof g);
    if (glob("/dev/fastrpc*", 0, NULL, &g) == 0) {
        for (size_t i = 0; i < g.gl_pathc; i++) {
            int fd = open(g.gl_pathv[i], O_RDWR | O_CLOEXEC);
            printf("%-32s open(O_RDWR) -> %s\n", g.gl_pathv[i], fd >= 0 ? "ok" : strerror(errno));
            if (fd >= 0) close(fd);
        }
        globfree(&g);
        return 0;
    }
    printf("no /dev/fastrpc* nodes\n");
    return 1;
}

int main(int argc, char **argv) {
    if (argc < 2) {
        fprintf(stderr, "usage: %s <probe|status|unlock|open <uri>|dev>\n", argv[0]);
        return 2;
    }
    if (!strcmp(argv[1], "dev")) return cmd_dev();
    if (load_lib() != 0) return 3;
    if (!strcmp(argv[1], "probe"))  return cmd_probe();
    if (!strcmp(argv[1], "status")) return cmd_status();
    if (!strcmp(argv[1], "unlock")) return cmd_unlock();
    if (!strcmp(argv[1], "open") && argc > 2) return cmd_open(argv[2]);
    fprintf(stderr, "unknown command: %s\n", argv[1]);
    return 2;
}
