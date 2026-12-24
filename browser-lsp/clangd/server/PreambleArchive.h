// Turns a preamble, i.e. the parsed #include block of a program, into bytes and
// back, so that the browser can keep it for the user's next visit.

#ifndef PREAMBLE_ARCHIVE_H
#define PREAMBLE_ARCHIVE_H

#include "Preamble.h"
#include "llvm/ADT/StringRef.h"
#include "llvm/Support/Allocator.h"
#include <memory>
#include <optional>
#include <string>
#include <vector>

namespace clang::clangd {

class PreambleArchive : public PreambleStore {
public:
  /// Provides a preamble that a previous session saved; takes ownership of the
  /// malloc'ed memory.
  void setSaved(char *Data, size_t Size);

  std::optional<Restored> restore(PathRef FileName,
                                  const CompilerInvocation &CI,
                                  const ParseInputs &Inputs) override;
  void onStdlibIndexed(const IndexFileIn &Index) override;
  bool hasStdlibIndex() const override { return !StdlibIndex.empty(); }
  void onBuilt(std::shared_ptr<const PreambleData> Preamble) override;
  void onIndexed(const include_cleaner::PragmaIncludes &Pragmas,
                 const IndexFileIn &Index) override;

private:
  static bool canSave(const PreambleData &Preamble);
  /// Everything but the serialized AST and the indexes.
  static std::string describe(const PreambleData &Preamble, size_t IndexSize,
                              size_t StdlibIndexSize);

  std::unique_ptr<char, llvm::FreeDeleter> Saved;
  size_t SavedSize = 0;
  std::weak_ptr<const PreambleData> Latest;
  std::string StdlibIndex;
};

} // namespace clang::clangd

#endif
