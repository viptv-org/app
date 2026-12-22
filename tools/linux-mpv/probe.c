#include <dlfcn.h>
#include <locale.h>
#include <mpv/client.h>
#include <mpv/render.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#define SYMBOLS(X) \
    X(mpv_create) X(mpv_initialize) X(mpv_set_option_string) X(mpv_set_property_string) \
    X(mpv_get_property) X(mpv_get_property_string) X(mpv_free) X(mpv_command) X(mpv_wait_event) \
    X(mpv_request_log_messages) X(mpv_render_context_create) X(mpv_render_context_update) \
    X(mpv_render_context_render) X(mpv_render_context_free) X(mpv_terminate_destroy)
#define DECLARE(name) static __typeof__(name) *p_##name;
SYMBOLS(DECLARE)

static const char *const USAGE =
    "usage: smoke-probe play|bench|audio|subtitle|list <runtime-dir> <media> [option=value ...]\n"
    "       smoke-probe coexist <runtime-dir> <host-library>...\n"
    "       smoke-probe avx2\n"
    "  play      render decoded frames through the software render context\n"
    "  bench     decode everything untimed and report frames per second\n"
    "  audio     require an advancing audio clock on the output $EXPECT_AO\n"
    "  subtitle  require subtitle text equal to $EXPECT_SUBTITLE\n"
    "  list      print outputs, decoders, demuxers, protocols and hwdecs\n"
    "  coexist   load each host library alone, after libmpv and before libmpv\n"
    "  avx2      execute one AVX2 instruction, which a baseline CPU rejects\n";

static const char *const TONE_MAP =
    "zscale=t=linear:npl=100,format=gbrpf32le,zscale=p=bt709,"
    "tonemap=tonemap=mobius:desat=0,zscale=t=bt709:m=bt709:r=tv,format=yuv420p";

static double seconds(clockid_t clock) {
    struct timespec ts;
    clock_gettime(clock, &ts);
    return ts.tv_sec + ts.tv_nsec / 1e9;
}

static double now(void) { return seconds(CLOCK_MONOTONIC); }

static void fail(const char *what, int code) {
    fprintf(stderr, "%s failed: %d\n", what, code);
    exit(1);
}

static double number(mpv_handle *mpv, const char *name, double fallback) {
    double value;
    return p_mpv_get_property(mpv, name, MPV_FORMAT_DOUBLE, &value) < 0 ? fallback : value;
}

static void print_property(mpv_handle *mpv, const char *name) {
    char *value = p_mpv_get_property_string(mpv, name);
    printf("%s=%s\n", name, value ? value : "");
    p_mpv_free(value);
}

static mpv_event *next_event(mpv_handle *mpv, double timeout) {
    mpv_event *event = p_mpv_wait_event(mpv, timeout);
    if (event->event_id == MPV_EVENT_LOG_MESSAGE) {
        mpv_event_log_message *message = event->data;
        fprintf(stderr, "[%s] %s", message->prefix, message->text);
    }
    if (event->event_id == MPV_EVENT_END_FILE) {
        mpv_event_end_file *end = event->data;
        if (end->reason == MPV_END_FILE_REASON_ERROR) fail("playback", end->error);
    }
    return event;
}

__attribute__((target("avx2"))) static int avx2(void) {
    unsigned char bytes[32];
    __asm__ volatile("vpabsb %%ymm0, %%ymm0\n\tvmovdqu %%ymm0, %0" : "=m"(bytes) : : "xmm0");
    puts("AVX2 executed");
    return 0;
}

static int list(mpv_handle *mpv) {
    static const char *const help[] = {"ao", "hwdec", "gpu-hwdec-interop"};
    p_mpv_request_log_messages(mpv, "info");
    for (size_t i = 0; i < sizeof help / sizeof help[0]; i++) {
        fprintf(stderr, "== %s\n", help[i]);
        p_mpv_set_property_string(mpv, help[i], "help");
        while (next_event(mpv, 0.3)->event_id != MPV_EVENT_NONE) {}
    }
    print_property(mpv, "mpv-version");
    print_property(mpv, "ffmpeg-version");
    print_property(mpv, "demuxer-lavf-list");
    print_property(mpv, "protocol-list");
    print_property(mpv, "decoder-list");
    return 0;
}

static int bench(mpv_handle *mpv) {
    double wall = now(), cpu = seconds(CLOCK_PROCESS_CPUTIME_ID), deadline = wall + 300;
    double frames = 0;
    while (now() < deadline) {
        mpv_event *event = next_event(mpv, 0.05);
        frames = number(mpv, "estimated-frame-number", frames);
        if (event->event_id == MPV_EVENT_END_FILE) break;
        char *eof = p_mpv_get_property_string(mpv, "eof-reached");
        int done = eof && strcmp(eof, "yes") == 0;
        p_mpv_free(eof);
        if (done) break;
    }
    wall = now() - wall;
    cpu = seconds(CLOCK_PROCESS_CPUTIME_ID) - cpu;
    frames += 1;
    printf("mpv bench: frames=%.0f wall=%.2f cpu=%.2f fps=%.1f cpu_ms_per_frame=%.2f\n",
           frames, wall, cpu, frames / wall, cpu * 1000 / frames);
    return 0;
}

static int audio(mpv_handle *mpv) {
    double deadline = now() + 15, first = -1, last = -1;
    while (now() < deadline && !(first >= 0 && last - first > 0.5)) {
        next_event(mpv, 0.05);
        double pts = number(mpv, "audio-pts", -1);
        if (pts >= 0 && first < 0) first = pts;
        if (pts >= 0) last = pts;
    }
    char *output = p_mpv_get_property_string(mpv, "current-ao");
    printf("mpv audio: current-ao=%s advanced=%.2f\n", output ? output : "none", last - first);
    const char *expected = getenv("EXPECT_AO");
    int ok = output && expected && strcmp(output, expected) == 0 && first >= 0 && last - first > 0.5;
    p_mpv_free(output);
    if (!ok) fprintf(stderr, "no advancing audio clock on the expected output\n");
    return !ok;
}

static int subtitle(mpv_handle *mpv) {
    const char *expected = getenv("EXPECT_SUBTITLE");
    double deadline = now() + 10;
    int ok = 0;
    char last[512] = "";
    while (!ok && expected && now() < deadline) {
        next_event(mpv, 0.05);
        char *text = p_mpv_get_property_string(mpv, "sub-text");
        if (text && *text) snprintf(last, sizeof last, "%s", text);
        ok = strcmp(last, expected) == 0;
        p_mpv_free(text);
    }
    printf("mpv subtitle: %s\n", last);
    if (!ok) fprintf(stderr, "subtitle text differs from the expected text\n");
    return !ok;
}

static int play(mpv_handle *mpv, mpv_render_context *render) {
    enum { WIDTH = 160, HEIGHT = 90 };
    static unsigned char pixels[HEIGHT * WIDTH * 4] __attribute__((aligned(64)));
    size_t stride = WIDTH * 4;
    int size[2] = {WIDTH, HEIGHT}, block = 0, frames = 0, picture = 0;
    double deadline = now() + 60;
    while (now() < deadline && !(frames >= 5 && picture)) {
        next_event(mpv, 0.01);
        if (!(p_mpv_render_context_update(render) & MPV_RENDER_UPDATE_FRAME)) continue;
        memset(pixels, 0, sizeof pixels);
        mpv_render_param params[] = {
            {MPV_RENDER_PARAM_SW_SIZE, size},
            {MPV_RENDER_PARAM_SW_FORMAT, (void *)"rgb0"},
            {MPV_RENDER_PARAM_SW_STRIDE, &stride},
            {MPV_RENDER_PARAM_SW_POINTER, pixels},
            {MPV_RENDER_PARAM_BLOCK_FOR_TARGET_TIME, &block},
            {MPV_RENDER_PARAM_INVALID, NULL},
        };
        int rc = p_mpv_render_context_render(render, params);
        if (rc < 0) fail("render", rc);
        frames++;
        for (size_t i = 0; i < sizeof pixels; i += 4) picture |= pixels[i] | pixels[i + 1] | pixels[i + 2];
    }
    printf("mpv probe: frames=%d picture=%d", frames, picture != 0);
    char *codec = p_mpv_get_property_string(mpv, "video-format");
    char *hwdec = p_mpv_get_property_string(mpv, "hwdec-current");
    printf(" codec=%s hwdec=%s\n", codec ? codec : "none", hwdec ? hwdec : "none");
    p_mpv_free(codec);
    p_mpv_free(hwdec);
    if (frames < 5 || !picture) { fprintf(stderr, "no decoded picture rendered\n"); return 1; }
    return 0;
}

static int loads(const char *first, const char *second) {
    fflush(NULL);
    pid_t child = fork();
    if (child < 0) fail("fork", child);
    if (child == 0) {
        const char *libraries[] = {first, second};
        for (int i = 0; i < 2; i++) {
            if (!libraries[i] || dlopen(libraries[i], RTLD_NOW | RTLD_LOCAL)) continue;
            fprintf(stderr, "%s%s%s: %s\n", libraries[i], i ? " after " : "", i ? first : "", dlerror());
            _exit(1);
        }
        _exit(0);
    }
    int status = 0;
    return waitpid(child, &status, 0) == child && WIFEXITED(status) && WEXITSTATUS(status) == 0;
}

static int coexist(const char *library, int count, char **hosts) {
    int failures = 0;
    for (int i = 0; i < count; i++) {
        int ok = loads(hosts[i], NULL) && loads(library, hosts[i]) && loads(hosts[i], library);
        printf("mpv coexist: %s %s\n", hosts[i], ok ? "ok" : "FAILED");
        failures += !ok;
    }
    return failures != 0;
}

int main(int argc, char **argv) {
    if (argc == 2 && !strcmp(argv[1], "avx2")) return avx2();
    if (argc < 4) { fputs(USAGE, stderr); return 2; }
    const char *mode = argv[1];
    int is_play = !strcmp(mode, "play"), is_bench = !strcmp(mode, "bench");
    int is_audio = !strcmp(mode, "audio"), is_subtitle = !strcmp(mode, "subtitle"), is_list = !strcmp(mode, "list");
    int is_coexist = !strcmp(mode, "coexist");
    if (!(is_coexist || is_play || is_bench || is_audio || is_subtitle || is_list)) { fputs(USAGE, stderr); return 2; }
    char library[4096];
    snprintf(library, sizeof library, "%s/libmpv.so.2", argv[2]);
    if (is_coexist) return coexist(library, argc - 3, argv + 3);
    void *handle = dlopen(library, RTLD_NOW | RTLD_LOCAL);
    if (!handle) { fprintf(stderr, "dlopen %s: %s\n", library, dlerror()); return 1; }
#define RESOLVE(name) \
    if (!(p_##name = (__typeof__(name) *)dlsym(handle, #name))) { fprintf(stderr, "missing %s\n", #name); return 1; }
    SYMBOLS(RESOLVE)
    setlocale(LC_ALL, "");
    setlocale(LC_NUMERIC, "C");
    mpv_handle *mpv = p_mpv_create();
    if (!mpv) { fprintf(stderr, "mpv_create failed\n"); return 1; }
    const char *defaults[][2] = {
        {"config", "no"}, {"terminal", "no"}, {"pause", "yes"}, {"keep-open", "yes"},
        {"vo", is_play ? "libmpv" : "null"}, {"ao", is_audio ? "" : "null"},
        {"hwdec", is_play ? "auto-safe" : "no"}, {"video-timing-offset", "0"},
        {"sub-auto", "no"}, {"sid", is_subtitle ? "auto" : "no"},
        {"untimed", is_bench ? "yes" : "no"}, {"framedrop", is_bench ? "no" : "vo"},
        {"audio", is_audio ? "auto" : "no"}, {"video", is_audio ? "no" : "auto"},
    };
    for (size_t i = 0; i < sizeof defaults / sizeof defaults[0]; i++) {
        int rc = p_mpv_set_option_string(mpv, defaults[i][0], defaults[i][1]);
        if (rc < 0) fail(defaults[i][0], rc);
    }
    for (int i = 4; i < argc; i++) {
        char name[256];
        const char *value = strchr(argv[i], '=');
        if (!value || (size_t)(value - argv[i]) >= sizeof name) { fputs(USAGE, stderr); return 2; }
        snprintf(name, sizeof name, "%.*s", (int)(value - argv[i]), argv[i]);
        value++;
        int rc = p_mpv_set_option_string(mpv, name, !strcmp(value, "tone-map") ? TONE_MAP : value);
        if (rc < 0) fail(name, rc);
    }
    if (getenv("PROBE_LOG")) p_mpv_request_log_messages(mpv, getenv("PROBE_LOG"));
    int rc = p_mpv_initialize(mpv);
    if (rc < 0) fail("mpv_initialize", rc);
    int result = 0;
    if (is_list) {
        result = list(mpv);
    } else {
        mpv_render_context *render = NULL;
        if (is_play) {
            mpv_render_param params[] = {
                {MPV_RENDER_PARAM_API_TYPE, (void *)MPV_RENDER_API_TYPE_SW}, {MPV_RENDER_PARAM_INVALID, NULL}};
            rc = p_mpv_render_context_create(&render, mpv, params);
            if (rc < 0) fail("render context", rc);
        }
        const char *load[] = {"loadfile", argv[3], "replace", NULL};
        rc = p_mpv_command(mpv, load);
        if (rc < 0) fail("loadfile", rc);
        double deadline = now() + 60;
        while (next_event(mpv, 0.1)->event_id != MPV_EVENT_FILE_LOADED)
            if (now() > deadline) fail("load timeout", 0);
        rc = p_mpv_set_property_string(mpv, "pause", "no");
        if (rc < 0) fail("unpause", rc);
        result = is_play ? play(mpv, render) : is_bench ? bench(mpv) : is_audio ? audio(mpv) : subtitle(mpv);
        if (render) p_mpv_render_context_free(render);
    }
    p_mpv_terminate_destroy(mpv);
    return result;
}
