#!/usr/bin/env python3
"""Generate libviptv-host: call-through stubs for host libraries that libmpv must run without.

Each stub is renamed (viptv_host_<symbol>) so the runtime never interposes the real symbol in the
JVM's global scope. viptv_host_load(group) opens the library and fills every slot, or returns 0.
"""
from pathlib import Path
import sys


def parse(text):
    groups = {}
    for line in text.splitlines():
        if line and not line.startswith(" "):
            name, soname = line.split()
            symbols = groups.setdefault(name, (soname, []))[1]
        else:
            symbols.extend(line.split())
    return groups


LOADER = """\
#include <dlfcn.h>
#include <pthread.h>
#include <stddef.h>
#include <string.h>

struct slot { const char *symbol; void **address; };
struct group { const char *name, *sonames[3]; const struct slot *slots; int state; };
%s
static struct group groups[] = {
%s};
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;

static int load(struct group *group) {
    void *library = NULL;
    for (size_t i = 0; group->sonames[i] && !library; i++)
        library = dlopen(group->sonames[i], RTLD_NOW | RTLD_LOCAL);
    if (!library) return 0;
    for (const struct slot *slot = group->slots; slot->symbol; slot++) {
        if (!(*slot->address = dlsym(library, slot->symbol))) {
            dlclose(library);
            return 0;
        }
    }
    return 1;
}

__attribute__((visibility("default"))) int viptv_host_load(const char *name) {
    int loaded = 1;
    pthread_mutex_lock(&lock);
    for (size_t i = 0; i < sizeof groups / sizeof groups[0]; i++) {
        if (strcmp(groups[i].name, name)) continue;
        if (!groups[i].state) groups[i].state = load(&groups[i]) ? 1 : -1;
        loaded = groups[i].state > 0;
    }
    pthread_mutex_unlock(&lock);
    return loaded;
}
"""


def main():
    groups = parse(Path(sys.argv[1]).read_text())
    output = Path(sys.argv[2])
    symbols = [symbol for _, names in groups.values() for symbol in names]
    if len(symbols) != len(set(symbols)):
        raise SystemExit("a host symbol is listed twice")
    (output / "viptv-host.h").write_text(
        "#ifndef VIPTV_HOST_H\n#define VIPTV_HOST_H\n#ifndef __ASSEMBLER__\n"
        + "".join(f"#define {s} viptv_host_{s}\n" for s in symbols)
        + "#ifdef __cplusplus\nextern \"C\"\n#endif\nint viptv_host_load(const char *group);\n#endif\n#endif\n")
    (output / "stubs.S").write_text("\n".join(
        f".text\n.p2align 4\n.globl viptv_host_{s}\n.type viptv_host_{s}, @function\nviptv_host_{s}:\n"
        f"    jmp *slot_{s}(%rip)\n.size viptv_host_{s}, . - viptv_host_{s}\n"
        f".bss\n.p2align 3\n.globl slot_{s}\n.hidden slot_{s}\nslot_{s}: .zero 8" for s in symbols)
        + '\n.section .note.GNU-stack,"",@progbits\n')
    tables, rows = [], []
    for index, (name, (soname, names)) in enumerate(groups.items()):
        tables += [f"extern __attribute__((visibility(\"hidden\"))) void *slot_{s};" for s in names]
        entries = "".join(f'    {{"{s}", &slot_{s}}},\n' for s in names)
        tables.append(f"static const struct slot slots_{index}[] = {{\n{entries}    {{NULL, NULL}}}};")
        sonames = ", ".join(f'"{item}"' for item in soname.split(","))
        rows.append(f'    {{"{name}", {{{sonames}}}, slots_{index}, 0}},\n')
    (output / "loader.c").write_text(LOADER % ("\n".join(tables), "".join(rows)))


if __name__ == "__main__":
    main()
