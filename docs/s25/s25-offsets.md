# S25+ (SM-S9360) — candidate baseline extraction

Status: **not supported** — this file records what could be derived from the stock boot image and
what is still missing. Nothing here is wired into `SeriesTable`; unknown firmware stays fail-closed.

## Source image

| | |
|---|---|
| File | `boot_a` (101 MB, sha256 recorded by the reporter) |
| Model / build | SM-S9360, `S9360ZCSCCZG1` (One UI / Android 15 generation) |
| Kernel | `6.6.98-android15-8-p5a696e2-abogkiS9360ZCSCCZG1-4k` |
| KMI | **android15-6.6** (matches the bundled `dfr_lkm-android15-6.6.ko`) |
| Kernel built | 2026-07-08, kleaf/clang 18, `modversions` enabled |
| Link base | `0xffffffc080000000` (kallsyms reconstruction, 114,268 symbols) |

Symbols were recovered from the stripped `Image` with kallsyms parsing (the image carries
`CONFIG_KALLSYMS` data, no ELF symtab).

## Offsets derived from symbols (`symbol - 0xffffffc080000000`)

| field | offset |
|---|---|
| `init_task_off` | `0x230e4c0` |
| `root_task_group_off` | `0x251cd80` |
| `misc_list_off` | `0x2439588` |
| `uinput_misc_off` | `0x245f4b8` |
| `simple_attr_read_off` | `0x409a30` |
| `simple_attr_write_off` | `0x409b84` |
| `debugfs_u64_get_off` | `0x64cf68` |
| `debugfs_u64_set_off` | `0x64cf7c` |
| `default_llseek_off` | `0x3c945c` |
| `call_usermodehelper_exec_work_off` | `0xd0eac` |
| `system_unbound_wq_off` | `0x22fae60` |
| `selinux_enforcing_off` | `0x255f5c0` (`selinux_state`, `enforcing` is the first member in 6.6) |
| `debugfs_u64_format_off` | not yet pinned (candidate `%llu\n` strings at `0x1434238`, `0x16b02c9`, …) |

## Fields that cannot be derived from the image

| field | why |
|---|---|
| `tracefs_event_id` | Runtime-assigned id of the `sched_blocked_reason` trace event (baseline value 110 on the reference kernel). Read it on the device: `/sys/kernel/tracing/events/sched/sched_blocked_reason/id` |
| `tracefs_worker_caller_off` | Link-time address of the instruction a blocked task is parked on (`get_wchan` value inside the recorded trace entry). It is a code-path/instruction offset, not a symbol — it has to be sampled on a running kernel. |
| `phys_offset` / `phys_load` | Physical memory constants. `phys_load` can be cross-checked with `kimage_voffset` (`phys_load = KIMAGE_TEXT_BASE - kimage_voffset`) once a runtime value is available; the chain treats it as a double-anchored candidate only. |

Both tracefs anchors are read by the chain at runtime as the `shell` uid. If `shell` cannot access
`/sys/kernel/tracing` on the target build, the slide-leak stage cannot work at all — that is the
first thing to test before any kernel write is attempted.

## Remaining unknowns beyond offsets

1. The write primitive (CVE-2026-43499 futex PI UAF) must still be present in 6.6.98 (built
   2026-07-08); a backported fix would invalidate the chain regardless of offsets.
2. Heap geometry and the `misc` / `simple_attr` carrier must be re-validated on 6.6 Samsung.
3. The bundled `dfr_lkm-android15-6.6.ko` reports `vermagic=6.6.127-4k-…`, i.e. it was built
   against a different 6.6 release than this device's 6.6.98; loading it here needs either a
   rebuild or force-load flags, neither of which is guaranteed.
