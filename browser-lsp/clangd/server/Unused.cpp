// Keeps parts of clang out of the binary that are of no use here: clangd only
// gets C++ programs for x86-64 Linux, and there are no files but the headers.
//
// LLVM has no build options for most of this. So each function below replaces
// one of LLVM's that is the only way to a lot of other code. The linker takes
// the first definition it sees (--allow-multiple-definition) and drops whatever
// nothing refers to any more. The functions can still be called, by strange
// programs and compiler options, and must not crash then.
//
// When LLVM is updated, it is fine to delete a function whose signature has
// changed. The numbers say how much larger the download gets without it.

#include "ByteCode/Context.h"
#include "DumpAST.h"
#include "Targets.h"
#include "Targets/OSTargets.h"
#include "Targets/X86.h"
#include "ToolChains/Linux.h"
#include "clang/APINotes/APINotesManager.h"
#include "clang/APINotes/APINotesReader.h"
#include "clang/AST/ASTTypeTraits.h"
#include "clang/AST/Mangle.h"
#include "clang/Driver/Driver.h"
#include "clang/Frontend/SARIFDiagnostic.h"
#include "clang/Parse/Parser.h"
#include "clang/Sema/Sema.h"
#include "llvm/Object/ObjectFile.h"
#include "llvm/ProfileData/InstrProfReader.h"
#include "llvm/Support/Unicode.h"

using namespace clang;

//===-- Other targets: 450 KB ---------------------------------------------===//

// clang reports an unknown target for nullptr.
std::unique_ptr<TargetInfo> targets::AllocateTarget(const llvm::Triple &Triple,
                                                    const TargetOptions &Opts) {
  if (!Triple.isOSLinux())
    return nullptr;
  if (Triple.getArch() == llvm::Triple::x86_64)
    return std::make_unique<LinuxTargetInfo<X86_64TargetInfo>>(Triple, Opts);
  if (Triple.getArch() == llvm::Triple::x86) // -m32
    return std::make_unique<LinuxTargetInfo<X86_32TargetInfo>>(Triple, Opts);
  return nullptr;
}

// The driver casts the tool chain to the class that belongs to its target. So
// it is asked for Linux on x86-64 whatever --target says.
const driver::ToolChain &
driver::Driver::getToolChain(const llvm::opt::ArgList &Args,
                             const llvm::Triple &Target) const {
  const llvm::Triple Default("x86_64-unknown-linux-gnu");
  const auto &Known = Target.isX86() && Target.isOSLinux() ? Target : Default;
  auto &TC = ToolChains[Known.str()];
  if (!TC)
    TC = std::make_unique<toolchains::Linux>(*this, Known, Args);
  return *TC;
}

// For CUDA and the like. Only the code for the CPU is looked at.
void driver::Driver::CreateOffloadingDeviceToolChains(Compilation &,
                                                      InputList &) {}

// Only targets that AllocateTarget() does not know need it.
MicrosoftMangleContext *
MicrosoftMangleContext::create(ASTContext &, DiagnosticsEngine &, bool) {
  return nullptr;
}

//===-- The experimental second constant evaluator: 250 KB ----------------===//

// Only -fexperimental-new-constant-interpreter uses it, and then no expression
// is constant. Delete this when clang uses it by default.
namespace clang::interp {
bool Context::isPotentialConstantExpr(State &, const FunctionDecl *) {
  return true;
}
void Context::isPotentialConstantExprUnevaluated(State &, const Expr *,
                                                 const FunctionDecl *) {}
bool Context::evaluateAsRValue(State &, const Expr *, APValue &) {
  return false;
}
bool Context::evaluate(State &, const Expr *, APValue &, ConstantExprKind) {
  return false;
}
bool Context::evaluateAsInitializer(State &, const VarDecl *, const Expr *,
                                    APValue &) {
  return false;
}
bool Context::evaluateDestruction(State &, const VarDecl *, APValue) {
  return false;
}
bool Context::evaluateCharRange(State &, const Expr *, const Expr *,
                                APValue &) {
  return false;
}
bool Context::evaluateCharRange(State &, const Expr *, const Expr *,
                                std::string &) {
  return false;
}
bool Context::evaluateString(State &, const Expr *, std::string &) {
  return false;
}
std::optional<uint64_t> Context::evaluateStrlen(State &, const Expr *) {
  return std::nullopt;
}
std::optional<uint64_t> Context::tryEvaluateObjectSize(State &, const Expr *,
                                                       unsigned) {
  return std::nullopt;
}
std::optional<bool> Context::evaluateWithSubstitution(State &,
                                                      const FunctionDecl *,
                                                      ArrayRef<const Expr *>,
                                                      const Expr *,
                                                      const Expr *) {
  return std::nullopt;
}
} // namespace clang::interp

//===-- The names of all characters, for "\N{DIGIT ONE}": 210 KB ----------===//

// Every name is accepted.
namespace llvm::sys::unicode {
std::optional<char32_t> nameToCodepointStrict(StringRef) { return U'?'; }
std::optional<LooseMatchingResult> nameToCodepointLooseMatching(StringRef) {
  return std::nullopt;
}
SmallVector<MatchForCodepointName> nearestMatchesForCodepointName(StringRef,
                                                                  std::size_t) {
  return {};
}
} // namespace llvm::sys::unicode

//===-- Microsoft's __asm: 80 KB ------------------------------------------===//

// Only with -fasm-blocks or -fms-extensions. It is skipped without a look at
// what is in it. GCC's asm("...") is still checked.
StmtResult Parser::ParseMicrosoftAsmStatement(SourceLocation AsmLoc) {
  if (Tok.is(tok::l_brace)) {
    ConsumeBrace();
    SkipUntil(tok::r_brace);
  } else {
    while (!Tok.isAtStartOfLine() && Tok.isNot(tok::r_brace) &&
           Tok.isNot(tok::eof))
      ConsumeAnyToken();
  }
  return Actions.ActOnNullStmt(AsmLoc);
}

//===-- Files that do not exist here --------------------------------------===//

// Object files: 90 KB.
llvm::Expected<std::unique_ptr<llvm::object::ObjectFile>>
llvm::object::ObjectFile::createObjectFile(MemoryBufferRef, llvm::file_magic,
                                           bool) {
  return createStringError("not supported in the browser");
}

// API notes, which add attributes to Objective-C headers: 80 KB.
void Sema::ProcessAPINotes(Decl *) {}
std::unique_ptr<api_notes::APINotesReader>
api_notes::APINotesManager::loadAPINotes(FileEntryRef) {
  return nullptr;
}

// Profiles, for -fprofile-use: 40 KB.
llvm::Expected<std::unique_ptr<llvm::IndexedInstrProfReader>>
llvm::IndexedInstrProfReader::create(const Twine &, vfs::FileSystem &,
                                     const Twine &) {
  return createStringError("not supported in the browser");
}

//===-- Output that nobody sees -------------------------------------------===//

// The AST as text: 100 KB.
void Decl::dump(raw_ostream &, bool, ASTDumpOutputFormat) const {}
void Stmt::dump() const {}
void DynTypedNode::dump(raw_ostream &, const ASTContext &) const {}
clangd::ASTNode clangd::dumpAST(const DynTypedNode &,
                                const syntax::TokenBuffer &,
                                const ASTContext &) {
  return {};
}

// -fdiagnostics-format=sarif: 50 KB.
void SARIFDiagnostic::emitDiagnosticMessage(FullSourceLoc, PresumedLoc,
                                            DiagnosticsEngine::Level, StringRef,
                                            ArrayRef<CharSourceRange>,
                                            DiagOrStoredDiag) {}

//===-- The analyzers of clang-ssaf-*: 40 KB ------------------------------===//

// A header of clang refers to these variables only to have them linked.
namespace clang::ssaf {
#define ANCHOR(NAME)                                                           \
  extern volatile int NAME;                                                    \
  volatile int NAME = 0;
#include "clang/ScalableStaticAnalysis/BuiltinAnchorSources.def"
} // namespace clang::ssaf
