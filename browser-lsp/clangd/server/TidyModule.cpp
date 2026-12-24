// clangd enables these clang-tidy checks when there is no .clang-tidy file
// (see provideDefaultChecks() in TidyProvider.cpp). Registering just them keeps
// the several hundred other checks out of the binary.

#include "clang-tidy/ClangTidyModule.h"
#include "clang-tidy/bugprone/IntegerDivisionCheck.h"
#include "clang-tidy/bugprone/SizeofExpressionCheck.h"
#include "clang-tidy/bugprone/SuspiciousMissingCommaCheck.h"
#include "clang-tidy/bugprone/UnusedRaiiCheck.h"
#include "clang-tidy/bugprone/UnusedReturnValueCheck.h"
#include "clang-tidy/misc/UnusedAliasDeclsCheck.h"
#include "clang-tidy/misc/UnusedUsingDeclsCheck.h"
#include "clang-tidy/readability/MisleadingIndentationCheck.h"

namespace clang::tidy {
namespace {

class DefaultChecksModule : public ClangTidyModule {
public:
  void addCheckFactories(ClangTidyCheckFactories &Factories) override {
    Factories.registerCheck<bugprone::IntegerDivisionCheck>(
        "bugprone-integer-division");
    Factories.registerCheck<bugprone::SizeofExpressionCheck>(
        "bugprone-sizeof-expression");
    Factories.registerCheck<bugprone::SuspiciousMissingCommaCheck>(
        "bugprone-suspicious-missing-comma");
    Factories.registerCheck<bugprone::UnusedRaiiCheck>("bugprone-unused-raii");
    Factories.registerCheck<bugprone::UnusedReturnValueCheck>(
        "bugprone-unused-return-value");
    Factories.registerCheck<misc::UnusedAliasDeclsCheck>(
        "misc-unused-alias-decls");
    Factories.registerCheck<misc::UnusedUsingDeclsCheck>(
        "misc-unused-using-decls");
    Factories.registerCheck<readability::MisleadingIndentationCheck>(
        "readability-misleading-indentation");
  }
};

ClangTidyModuleRegistry::Add<DefaultChecksModule>
    X("default-checks", "The checks clangd enables by default.");

} // namespace
} // namespace clang::tidy
