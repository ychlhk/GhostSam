# S25+ (SM-S9360) — extracted baseline

Status: **candidate, unvalidated**. The 17 fields below were extracted from the stock boot image and
cross-checked against the live device; nothing is wired into `SeriesTable` yet, so unknown firmware
stays fail-closed.

## Source

| | |
|---|---|
| Device | SM-S9360 (`pa2q`), build `S9360ZCSCCZG1` |
| Kernel | `6.6.98-android15-8-p5a696e2-abogkiS9360ZCSCCZG1-4k` (built 2026-07-08) |
| KMI | `android15-6.6` |
| Link base | `0xffffffc080000000` (`_text`, 114,268 kallsyms symbols recovered from `Image`) |
| Runtime `_text` | `0xffffffc080160000` → **slide `0x160000`** (64 KiB aligned, inside the chain's `0x1f0000` window) |

## Candidate line (`s25`)

| field | value | source |
|---|---|---|
| `tracefs_event_id` | `109` | `/sys/kernel/tracing/events/sched/sched_blocked_reason/id` on the device |
| `tracefs_worker_caller_off` | `0xd97ec` | `worker_thread` (`0xd9750`) + `0x9c`, matching a live record `caller=worker_thread+0x9c/0x334`; residual equals the measured slide |
| `root_task_group_off` | `0x251cd80` | symbol |
| `init_task_off` | `0x230e4c0` | symbol |
| `misc_list_off` | `0x2439588` | symbol |
| `uinput_misc_off` | `0x245f4b8` | symbol |
| `simple_attr_read_off` | `0x409a30` | symbol |
| `simple_attr_write_off` | `0x409b84` | symbol |
| `debugfs_u64_get_off` | `0x64cf68` | symbol |
| `debugfs_u64_set_off` | `0x64cf7c` | symbol |
| `default_llseek_off` | `0x3c945c` | symbol |
| `debugfs_u64_format_off` | `0x1797475` | `fops_u64_open`: `adrp x4,+0x475` → `%llu\n` at that address (bytes verified) |
| `call_usermodehelper_exec_work_off` | `0xd0eac` | symbol |
| `system_unbound_wq_off` | `0x22fae60` | symbol |
| `selinux_enforcing_off` | `0x255f5c0` | `selinux_state`; `enforcing` is the first member in 6.6 |
| `phys_offset` | `0x80000000` | DRAM base (`PAGE_OFFSET` linear map) |
| `phys_load` | `0xa8170000` | `/proc/iomem` "Kernel code"; consistent with `kimage_voffset = _text_virt - phys_load` |

Cross-checks that passed:

* `_text` (runtime) − `_text` (image) = `0x160000`, and `worker_thread+0x9c` + that slide matches the
  runtime `caller` value: the slide-leak arithmetic closes.
* `sched_blocked_reason/format` confirms `field:void* caller; offset:16; size:8` — the chain reads
  `record + 16`.
* `phys_load` derived from `/proc/iomem` agrees with the `kimage_voffset` relation used by `root.c`.

## Still missing before this can run

1. A `s25` series in `exploit/src/series/` (pselect chain, `KSU_KMI=android15-6.6`) plus a Makefile
   target and `SeriesTable` row; `verifyPayloads` needs `payloads/s25/preload.so` + `su_daemon`.
2. Runtime validation: CVE-2026-43499 must still be present in 6.6.98 (July 2026 build), and the
   heap geometry / `misc`–`simple_attr` carrier must line up on this kernel.
3. The dirtyfrag LKM shipped for `android15-6.6` reports `vermagic=6.6.127-…`; it does not match this
   device's 6.6.98 and has to be rebuilt or force-loaded.
4. A recovery path (Odin + `S9360ZCSCCZG1` firmware) before any kernel write is attempted.
