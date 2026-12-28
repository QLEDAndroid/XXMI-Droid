---
name: xxmi-transpile-verify
description: Fast local verification loop for compiling PC ZZMI/XXMI mods into .xxmivk bundles and validating C++20 mmap ABI parity before pushing to CI.
---
# XXMI Transpile & ABI Verify

## Steps

1. Transpile a mod `.ini`:
   ```bash
   python3 -m transpiler.xxmi_transpile --ini "<path/to/Mod.ini>" --out "build/mod.xxmivk" --tex-mode auto --max-tex-dim 1024
   ```
2. Run the full cross-language test suite (Python compiler + `g++ -std=c++20 -Wall -Wextra -Werror` `mmap` reader):
   ```bash
   python3 -m unittest discover -s tests -v
   ```
3. Check the JSON summary for `warnings` (e.g., dangling resource refs or missing files) and verify `assets`, `rules`, and `insts` counts match expectations.
