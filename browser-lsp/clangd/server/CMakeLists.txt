# Added to the LLVM build through LLVM_EXTERNAL_PROJECTS; links clangd's own
# libraries with an entry point that is driven message by message from JS.

set(TIDY ${LLVM_MAIN_SRC_DIR}/../clang-tools-extra/clang-tidy)
set(CLANGD ${LLVM_MAIN_SRC_DIR}/../clang-tools-extra/clangd)
set(CLANG ${LLVM_MAIN_SRC_DIR}/../clang)

add_executable(clangd-wasm
  main.cpp
  PreambleArchive.cpp
  TidyModule.cpp
  Unused.cpp
  ${TIDY}/bugprone/IntegerDivisionCheck.cpp
  ${TIDY}/bugprone/SizeofExpressionCheck.cpp
  ${TIDY}/bugprone/SuspiciousMissingCommaCheck.cpp
  ${TIDY}/bugprone/UnusedRaiiCheck.cpp
  ${TIDY}/bugprone/UnusedReturnValueCheck.cpp
  ${TIDY}/misc/UnusedAliasDeclsCheck.cpp
  ${TIDY}/misc/UnusedUsingDeclsCheck.cpp
  ${TIDY}/readability/MisleadingIndentationCheck.cpp
  # Tweaks register themselves from static constructors, so they must be linked
  # as objects rather than through a library.
  $<TARGET_OBJECTS:obj.clangDaemonTweaks>)
llvm_update_compile_flags(clangd-wasm)
set_target_properties(clangd-wasm PROPERTIES SUFFIX .js
  RUNTIME_OUTPUT_DIRECTORY ${LLVM_RUNTIME_OUTPUT_INTDIR})

target_include_directories(clangd-wasm PRIVATE
  ${CLANGD} ${CLANGD}/../include-cleaner/include ${TIDY}/..
  ${CLANG}/include ${LLVM_BINARY_DIR}/tools/clang/include
  ${LLVM_BINARY_DIR}/tools/clang/tools/extra/clangd
  ${LLVM_BINARY_DIR}/tools/clang/tools/extra/clang-tidy
  # For Unused.cpp.
  ${CLANG}/lib/AST ${CLANG}/lib/Basic ${CLANG}/lib/Driver)

target_link_libraries(clangd-wasm PRIVATE
  clangDaemon clangdSupport clangTidy clangTidyUtils clangIncludeCleaner
  clangAnalysis clangAST clangASTMatchers clangBasic clangFormat clangFrontend
  clangLex clangSema clangTooling clangToolingCore clangToolingInclusions
  clangToolingRefactoring clangToolingSyntax
  LLVMX86Info LLVMSupport LLVMTargetParser LLVMFrontendOpenMP LLVMOption)

set(CLANGD_WASM_LINK_FLAGS "" CACHE STRING "Extra emcc link flags")
separate_arguments(EXTRA_FLAGS UNIX_COMMAND "${CLANGD_WASM_LINK_FLAGS}")
target_link_options(clangd-wasm PRIVATE
  # Unused.cpp replaces functions of the libraries, which are linked after it.
  -Wl,--allow-multiple-definition
  # Optimize a second time, harder: 1% smaller and 2% faster. Linking with -O3
  # would rename the exports that worker.js uses.
  -sBINARYEN_EXTRA_PASSES=-O3
  -sMODULARIZE=1 -sEXPORT_ES6=1 -sENVIRONMENT=web,worker,node
  # All input comes from clangd's virtual file system, see main.cpp.
  -sFILESYSTEM=0
  -sALLOW_MEMORY_GROWTH=1 -sINITIAL_MEMORY=128MB -sMAXIMUM_MEMORY=2GB
  -sSTACK_SIZE=16MB
  -sEXIT_RUNTIME=0 -sINVOKE_RUN=0
  -sEXPORTED_FUNCTIONS=_malloc,_free,_clangd_mount,_clangd_set_saved_preamble,_clangd_start,_clangd_message,_clangd_idle,_clang_continue_on_new_stack
  -sEXPORTED_RUNTIME_METHODS=HEAPU8,stringToNewUTF8,wasmMemory
  -sINCOMING_MODULE_JS_API=instantiateWasm,printErr
  ${EXTRA_FLAGS})
