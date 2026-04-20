# Identification of SCE PS2 SDK functions

For some tasks, such as reverse engineering or recompilation, it is very useful to know which functions in a PS2 ELF are functions from Sony's PS2 SDK.
Not only can you (or the AI) glean their function from the names and documentation for easier reverse engineering, but recompilation can replace them by custom implementations for the target host.

## Requirements

For executing the releases, you need JRE21+.

For building, you need Gradle 8+, Ghidra 12+, and JDK21+.

## CLI Example

Either execute after building your own:
```bash
./gradlew run :symboldb:app:run --args 'scan "Valkyrie Profile 2 - Silmeria (Japan, Korea)/files/SLPM_664.19"'
```

Or execute the .jar file from the GitHub releases:
```bash
java -jar symboldb.jar scan 'Valkyrie Profile 2 - Silmeria (Japan, Korea)/files/SLPM_664.19'
```

(Obviously, specify the ELF file you want to investigate.)

This will result in:

```
...
001229A8,sceGsSetDefStoreImage,320,libgraph,07354c9b90ce316c58bb744d04408a5442d62fd2,00000000
00122AE8,sceGsExecLoadImage,380,libgraph,9857fc8fb4842071156c61e28cb5f227103e8b69,dddccc7e
00122C68,sceGsPutIMR,60,libgraph,f2437505e23f9cf20fba45793b5e52a351edcf28,21a89a11
00122CA8,sceGsSetHalfOffset,136,libgraph,6111fff298806920f0db8c71f26138b96421b422,00000000
00122CA8,sceGsSetHalfOffset2,136,libgraph,6111fff298806920f0db8c71f26138b96421b422,00000000
00122D30,sceGsSetDefDrawEnv2,480,libgraph,e9e0269f9a8cade21700235061c69c17f9ebd8a0,e30c828c
00122F10,sceGsSetHalfOffset,136,libgraph,6111fff298806920f0db8c71f26138b96421b422,00000000
00122F10,sceGsSetHalfOffset2,136,libgraph,6111fff298806920f0db8c71f26138b96421b422,00000000
00122F98,sceGsGetIMR,28,libgraph,7ba17f652620d1a8770717ffc05543c774ba24f8,1a819077
00122FB8,WaitDma,112,libdma,6e54d49d191942c637989b1f7f19f203117e2839,d1b283c5
00123028,WatchDma,132,libdma,99eaea644dfea631017bfedc8ca7d6cf4d2357ce,7846f39e
001230B0,CheckAddress,40,libdma,1e8792ca3bdeb56dca042d47a5c07be4b77f24f8,00000000
001230D8,memclr,52,libdma,1a787d56e8013409a0bb30ab96e52478ae685330,00000000
00123110,sceDmaGetChan,40,libdma,407dcd268ed3f353e5b22576b39bcc253bb111c6,0bfe8910
00123138,sceDmaReset,220,libdma,a769ac74d20e8d8fbe9cf1699177d61a6a95dd9a,c0e58b1d
00123218,sceDmaPutEnv,472,libdma,197fd27bf363d9cec540fba6007c2d84e67870dd,3c9be692
001233F0,sceDmaGetEnv,56,libdma,1f259f8a2a54b043f90d45a5e40f25eb5260e401,d6ed632d
00123428,sceDmaPutStallAddr,20,libdma,ac4f5690a12e19b2124423985b3d43c568dea91b,00000000
00123440,sceDmaSend,104,libdma,68a0e8ca50f887513d5cfad3c8567309e6368831,e9e7342b
...
```

Each row contains one identified function with the following columns:
- absolute address (note that this may be different from the loaded virtual address, and it's also not the file offset)
- function name
- size
- PS2 SDK library name
- function hash (this is custom, but similar to e.g. Ghidra's FunctionID)
- variant hash

Note that the identification accuracy seems to be very high, but not 100% (there are both false positives, mostly for extremely short functions, and false negatives).

Also note that there is also actually versioning information in the symbol database, but it's not output.

## Building

```bash
./gradlew build
```

## Design notes

### Why not FunctionID or similar?

- I wanted the algorithm itself to be independent of Ghidra so it's reusable in other projects.
- FunctionID does not perform that well with short functions and uses no PS2 specific information.
- FunctionID primarily uses function hashes, this algorithm checks the actual bytes, so it also more easily works for identifying function bounds. 

## Ghidra integration

In addition to the command line tool, there's also a (work in progress!) Ghidra plugin to detect PS2 SDK functions in `ghidra-emotionengine-reloaded` ELFs.
The idea is to not only identify the functions, but also annotate them with their correct signature.

## Structure of this repository

### Standalone

- `symboldb`: The heart of this repository. Contains the algorithm to detect PS2 SDK functions.

### Ghidra

- `ghidra-scesdk-detection`: a Ghidra plugin that detects PS2 SDK functions and annotates useful information
- `scesdk`: contains types and signatures for PS2 SDK functions
- `gdtbuilder`: build a .GDT type database containing the PS2 SDK types
