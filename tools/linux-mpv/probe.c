#include <dlfcn.h>
#include <locale.h>
#include <mpv/client.h>
#include <mpv/render.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

static double now(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec + ts.tv_nsec / 1e9;
}

int main(int argc, char **argv) {
    if (argc != 3) { fprintf(stderr, "usage: %s <runtime-dir> <media>\n", argv[0]); return 2; }
    char library[4096];
    snprintf(library, sizeof library, "%s/libmpv.so.2", argv[1]);
    void *handle = dlopen(library, RTLD_NOW | RTLD_LOCAL);
    if (!handle) { fprintf(stderr, "dlopen %s: %s\n", library, dlerror()); return 1; }
    typeof(mpv_create) *p_mpv_create = (typeof(mpv_create) *)dlsym(handle, "mpv_create");
    typeof(mpv_initialize) *p_mpv_initialize = (typeof(mpv_initialize) *)dlsym(handle, "mpv_initialize");
    typeof(mpv_set_option_string) *p_mpv_set_option_string = (typeof(mpv_set_option_string) *)dlsym(handle, "mpv_set_option_string");
    typeof(mpv_set_property_string) *p_mpv_set_property_string = (typeof(mpv_set_property_string) *)dlsym(handle, "mpv_set_property_string");
    typeof(mpv_command) *p_mpv_command = (typeof(mpv_command) *)dlsym(handle, "mpv_command");
    typeof(mpv_wait_event) *p_mpv_wait_event = (typeof(mpv_wait_event) *)dlsym(handle, "mpv_wait_event");
    typeof(mpv_render_context_create) *p_mpv_render_context_create = (typeof(mpv_render_context_create) *)dlsym(handle, "mpv_render_context_create");
    typeof(mpv_render_context_update) *p_mpv_render_context_update = (typeof(mpv_render_context_update) *)dlsym(handle, "mpv_render_context_update");
    typeof(mpv_render_context_render) *p_mpv_render_context_render = (typeof(mpv_render_context_render) *)dlsym(handle, "mpv_render_context_render");
    typeof(mpv_render_context_free) *p_mpv_render_context_free = (typeof(mpv_render_context_free) *)dlsym(handle, "mpv_render_context_free");
    typeof(mpv_terminate_destroy) *p_mpv_terminate_destroy = (typeof(mpv_terminate_destroy) *)dlsym(handle, "mpv_terminate_destroy");
    if (!p_mpv_create || !p_mpv_initialize || !p_mpv_set_option_string || !p_mpv_set_property_string ||
        !p_mpv_command || !p_mpv_wait_event || !p_mpv_render_context_create || !p_mpv_render_context_update ||
        !p_mpv_render_context_render || !p_mpv_render_context_free || !p_mpv_terminate_destroy) {
        fprintf(stderr, "missing libmpv symbols: %s\n", dlerror());
        return 1;
    }
    setlocale(LC_NUMERIC, "C");
    mpv_handle *mpv = p_mpv_create();
    if (!mpv) { fprintf(stderr, "mpv_create failed\n"); return 1; }
    const char *options[][2] = {
        {"config", "no"}, {"terminal", "no"}, {"input-default-bindings", "no"},
        {"vo", "libmpv"}, {"pause", "yes"}, {"keep-open", "yes"}, {"ao", "null"},
        {"hwdec", "auto-safe"}, {"network-timeout", "30"}, {"cache", "yes"},
        {"cache-pause-initial", "no"}, {"demuxer-max-bytes", "67108864"},
        {"demuxer-max-back-bytes", "16777216"}, {"demuxer-readahead-secs", "10"},
        {"video-timing-offset", "0"}, {"sub-auto", "no"}, {"sid", "no"},
    };
    for (size_t i = 0; i < sizeof options / sizeof options[0]; i++) {
        int option_rc = p_mpv_set_option_string(mpv, options[i][0], options[i][1]);
        if (option_rc < 0) { fprintf(stderr, "option %s failed: %d\n", options[i][0], option_rc); return 1; }
    }
    int rc = p_mpv_initialize(mpv);
    if (rc < 0) { fprintf(stderr, "mpv_initialize failed: %d\n", rc); return 1; }
    const char *tone_map = "zscale=t=linear:npl=100,format=gbrpf32le,zscale=p=bt709,tonemap=tonemap=mobius:desat=0,zscale=t=bt709:m=bt709:r=tv,format=yuv420p";
    const char *filter_command[] = {"vf", "set", tone_map, NULL};
    rc = p_mpv_command(mpv, filter_command);
    if (rc < 0) { fprintf(stderr, "tone-map filter chain failed: %d\n", rc); return 1; }
    mpv_render_context *render = NULL;
    mpv_render_param create_params[] = {
        {MPV_RENDER_PARAM_API_TYPE, (void *)MPV_RENDER_API_TYPE_SW},
        {MPV_RENDER_PARAM_INVALID, NULL},
    };
    rc = p_mpv_render_context_create(&render, mpv, create_params);
    if (rc < 0 || !render) { fprintf(stderr, "render context failed: %d\n", rc); return 1; }
    const char *load[] = {"loadfile", argv[2], "replace", NULL};
    rc = p_mpv_command(mpv, load);
    if (rc < 0) { fprintf(stderr, "loadfile failed: %d\n", rc); return 1; }
    double deadline = now() + 20;
    int loaded = 0;
    while (!loaded && now() < deadline) {
        mpv_event *event = p_mpv_wait_event(mpv, 0.1);
        if (event->event_id == MPV_EVENT_FILE_LOADED) loaded = 1;
        if (event->event_id == MPV_EVENT_END_FILE) {
            mpv_event_end_file *end = event->data;
            if (end->reason != MPV_END_FILE_REASON_EOF && end->reason != MPV_END_FILE_REASON_STOP) {
                fprintf(stderr, "load ended early: reason=%d error=%d\n", end->reason, end->error);
                return 1;
            }
        }
    }
    if (!loaded) { fprintf(stderr, "load timed out\n"); return 1; }
    rc = p_mpv_set_property_string(mpv, "pause", "no");
    if (rc < 0) { fprintf(stderr, "unpause failed: %d\n", rc); return 1; }
    enum { WIDTH = 160, HEIGHT = 90 };
    size_t stride = WIDTH * 4;
    unsigned char *pixels = calloc(HEIGHT, stride);
    if (!pixels) return 1;
    int size[2] = {WIDTH, HEIGHT};
    int block = 0;
    int frames = 0, picture = 0, ended = 0;
    deadline = now() + 20;
    while (now() < deadline && !(ended && picture)) {
        mpv_event *event = p_mpv_wait_event(mpv, 0.01);
        if (event->event_id == MPV_EVENT_END_FILE) ended = 1;
        uint64_t update = p_mpv_render_context_update(render);
        if (update & MPV_RENDER_UPDATE_FRAME) {
            memset(pixels, 0, HEIGHT * stride);
            mpv_render_param render_params[] = {
                {MPV_RENDER_PARAM_SW_SIZE, size},
                {MPV_RENDER_PARAM_SW_FORMAT, (void *)"rgb0"},
                {MPV_RENDER_PARAM_SW_STRIDE, &stride},
                {MPV_RENDER_PARAM_SW_POINTER, pixels},
                {MPV_RENDER_PARAM_BLOCK_FOR_TARGET_TIME, &block},
                {MPV_RENDER_PARAM_INVALID, NULL},
            };
            rc = p_mpv_render_context_render(render, render_params);
            if (rc < 0) { fprintf(stderr, "render failed: %d\n", rc); return 1; }
            frames++;
            for (size_t i = 0; i < HEIGHT * stride; i += 4) {
                if (pixels[i] || pixels[i + 1] || pixels[i + 2]) { picture = 1; break; }
            }
        }
    }
    p_mpv_render_context_free(render);
    p_mpv_terminate_destroy(mpv);
    dlclose(handle);
    free(pixels);
    printf("mpv probe: frames=%d picture=%d ended=%d\n", frames, picture, ended);
    if (frames < 1 || !picture) { fprintf(stderr, "no decoded picture rendered\n"); return 1; }
    return 0;
}
