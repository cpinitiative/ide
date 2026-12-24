#include "PreambleArchive.h"
#include "index/Serialization.h"
#include "support/Logger.h"
#include "clang/Basic/TokenKinds.h"
#include "clang/Tooling/Inclusions/StandardLibrary.h"
#include "llvm/Support/Endian.h"
#include "llvm/Support/JSON.h"
#include "llvm/Support/Regex.h"
#include "llvm/Support/VirtualFileSystem.h"
#include "llvm/Support/raw_ostream.h"
#include <emscripten/em_js.h>

// The host may keep the concatenation of the parts, for
// clangd_set_saved_preamble() in a later session.
EM_JS(void, postPreamble,
      (const char *A, size_t ASize, const char *B, size_t BSize, const char *C,
       size_t CSize, const char *D, size_t DSize),
      {
        const parts = [[A, ASize], [B, BSize], [C, CSize], [D, DSize]];
        Module['onPreamble'](parts.map(
            ([start, size]) => HEAPU8.slice(start, start + size)));
      })

namespace clang::clangd {

namespace json = llvm::json;

// Archive layout: { u32 description size, description (JSON), PCH, index of the
// preamble, index of the standard library or nothing }
//
// The host guarantees that an archive is intact and comes from the very same
// build. So this only checks whether it is for the preamble that is needed.

bool PreambleArchive::canSave(const PreambleData &Preamble) {
  // Nothing the user wrote is stored, except for the names of headers.
  static const llvm::Regex Allowed(
      "^[ \t]*(#[ \t]*(include[ \t]*<[^<>]+>|"
      "pragma[ \t]+GCC[ \t]+(optimize|target)[- \t(),.\"A-Za-z0-9_+=]*)"
      "[ \t]*)?\r?$");
  llvm::StringRef Rest = Preamble.Preamble.getContents();
  while (!Rest.empty()) {
    auto [Line, Next] = Rest.split('\n');
    if (!Allowed.match(Line))
      return false;
    Rest = Next;
  }
  // Not worth describing, because the lines above don't cause any of these. The
  // exception are errors, like that for a missing header.
  return Preamble.Diags.empty() && Preamble.Marks.empty() &&
         Preamble.Macros.Names.empty() && Preamble.Macros.MacroRefs.empty() &&
         Preamble.Macros.UnknownMacros.empty() &&
         Preamble.Macros.SkippedRanges.empty() &&
         !Preamble.MainIsIncludeGuarded && !Preamble.RequiredModules &&
         Preamble.Pragmas->IWYUPublic.empty() &&
         Preamble.Pragmas->IWYUExportBy.empty() &&
         Preamble.Pragmas->StdIWYUExportBy.empty() &&
         Preamble.Pragmas->ShouldKeep.empty();
}

std::string PreambleArchive::describe(const PreambleData &Preamble,
                                      size_t IndexSize,
                                      size_t StdlibIndexSize) {
  using HeaderID = IncludeStructure::HeaderID;
  const IncludeStructure &Includes = Preamble.Includes;
  json::Array Children, NotSelfContained, MainFileIncludes;
  for (unsigned ID = 0; ID < Includes.allHeaders().size(); ++ID) {
    json::Array IDs;
    for (HeaderID Child : Includes.IncludeChildren.lookup(HeaderID(ID)))
      IDs.push_back(static_cast<unsigned>(Child));
    Children.push_back(std::move(IDs));
  }
  for (const auto &[UID, ID] : Includes.UIDToIndex)
    if (Preamble.Pragmas->NonSelfContainedFiles.contains(UID))
      NotSelfContained.push_back(static_cast<unsigned>(ID));
  for (const Inclusion &Inc : Includes.MainFileIncludes)
    MainFileIncludes.push_back(
        json::Object{{"written", Inc.Written},
                     {"resolved", Inc.Resolved},
                     {"offset", Inc.HashOffset},
                     {"line", Inc.HashLine},
                     {"directive", static_cast<int>(Inc.Directive)},
                     {"kind", static_cast<int>(Inc.FileKind)},
                     {"id", *Inc.HeaderID}});
  std::string Result(4, '\0');
  llvm::raw_string_ostream(Result) << json::Value(json::Object{
      {"text", Preamble.Preamble.getContents()},
      {"endsAtStartOfLine",
       Preamble.Preamble.getBounds().PreambleEndsAtStartOfLine},
      {"directory", Preamble.CompileCommand.Directory},
      {"command", json::Array(Preamble.CompileCommand.CommandLine)},
      {"headers", json::Array(Includes.allHeaders())},
      {"children", std::move(Children)},
      {"notSelfContained", std::move(NotSelfContained)},
      {"mainFileIncludes", std::move(MainFileIncludes)},
      {"searchPaths", json::Array(Includes.SearchPathsCanonical)},
      {"indexSize", IndexSize},
      {"stdlibIndexSize", StdlibIndexSize}});
  llvm::support::endian::write32le(Result.data(), Result.size() - 4);
  return Result;
}

void PreambleArchive::onStdlibIndexed(const IndexFileIn &Index) {
  llvm::raw_string_ostream(StdlibIndex) << IndexFileOut(Index);
}

void PreambleArchive::onBuilt(std::shared_ptr<const PreambleData> Preamble) {
  Latest = std::move(Preamble);
}

void PreambleArchive::onIndexed(const include_cleaner::PragmaIncludes &Pragmas,
                                const IndexFileIn &Index) {
  auto Preamble = Latest.lock();
  // Skip preambles that were replaced meanwhile.
  if (!Preamble || Preamble->Pragmas.get() != &Pragmas || !canSave(*Preamble))
    return;
  std::string IndexBytes;
  llvm::raw_string_ostream(IndexBytes) << IndexFileOut(Index);
  llvm::StringRef Stdlib = StdlibIndex;
  // With this header, the index of the preamble has the whole library.
  if (llvm::any_of(Preamble->Includes.allHeaders(), [](llvm::StringRef Path) {
        return Path.ends_with("/bits/stdc++.h");
      }))
    Stdlib = "";
  std::string Description =
      describe(*Preamble, IndexBytes.size(), Stdlib.size());
  llvm::StringRef PCH = Preamble->Preamble.getPCH();
  postPreamble(Description.data(), Description.size(), PCH.data(), PCH.size(),
               IndexBytes.data(), IndexBytes.size(), Stdlib.data(),
               Stdlib.size());
}

void PreambleArchive::setSaved(char *Data, size_t Size) {
  Saved.reset(Data);
  SavedSize = Size;
}

std::optional<PreambleStore::Restored>
PreambleArchive::restore(PathRef FileName, const CompilerInvocation &CI,
                         const ParseInputs &Inputs) {
  auto Contents = llvm::MemoryBuffer::getMemBuffer(Inputs.Contents, FileName);
  auto Bounds = ComputePreambleBounds(CI.getLangOpts(), *Contents, 0);
  // The editor may open a document before it has received the text.
  if (!Saved || Bounds.Size == 0)
    return std::nullopt;
  // If this is not the right one, it is unlikely to be needed later.
  auto Data = std::exchange(Saved, nullptr);

  const char *Start = Data.get() + 4;
  size_t DescriptionSize = llvm::support::endian::read32le(Data.get());
  auto Parsed = json::parse(llvm::StringRef(Start, DescriptionSize));
  if (!Parsed) {
    elog("Bad preamble archive: {0}", Parsed.takeError());
    return std::nullopt;
  }
  const json::Object &Description = *Parsed->getAsObject();
  llvm::StringRef Text = *Description.getString("text");
  if (Text != Inputs.Contents.substr(0, Bounds.Size) ||
      Description.getBoolean("endsAtStartOfLine") !=
          Bounds.PreambleEndsAtStartOfLine ||
      Description.getString("directory") != Inputs.CompileCommand.Directory ||
      *Description.get("command") !=
          json::Value(json::Array(Inputs.CompileCommand.CommandLine)))
    return std::nullopt;

  llvm::StringRef Rest(Start + DescriptionSize,
                       SavedSize - 4 - DescriptionSize);
  auto TakeBack = [&](llvm::StringRef SizeKey) {
    llvm::StringRef Part = Rest.take_back(*Description.getInteger(SizeKey));
    Rest = Rest.drop_back(Part.size());
    return Part.str();
  };
  std::string Stdlib = TakeBack("stdlibIndexSize");
  std::string Index = TakeBack("indexSize");
  auto Preamble =
      std::make_shared<PreambleData>(PrecompiledPreamble::fromMemory(
          Text, Bounds.PreambleEndsAtStartOfLine, Rest));
  Preamble->Version = Inputs.Version;
  Preamble->CompileCommand = Inputs.CompileCommand;
  Preamble->TargetOpts = std::make_unique<TargetOptions>(CI.getTargetOpts());

  // This does what IncludeStructure::RecordHeaders does.
  using HeaderID = IncludeStructure::HeaderID;
  auto FS = Inputs.TFS->view(Inputs.CompileCommand.Directory);
  IncludeStructure &Includes = Preamble->Includes;
  include_cleaner::PragmaIncludes Pragmas;
  Includes.RealPathNames.clear();
  for (const json::Value &Path : *Description.getArray("headers")) {
    auto ID = static_cast<HeaderID>(Includes.RealPathNames.size());
    Includes.RealPathNames.push_back(Path.getAsString()->str());
    if (ID == IncludeStructure::MainFileID)
      continue;
    auto Status = FS->status(*Path.getAsString());
    if (!Status) {
      elog("Preamble archive needs a file that is gone: {0}", Path);
      return std::nullopt;
    }
    Includes.UIDToIndex.try_emplace(Status->getUniqueID(), ID);
  }
  const json::Array &Children = *Description.getArray("children");
  for (const auto &[ID, IDs] : llvm::enumerate(Children))
    for (const json::Value &Child : *IDs.getAsArray())
      Includes.IncludeChildren[HeaderID(ID)].push_back(
          HeaderID(*Child.getAsInteger()));
  for (const json::Value &ID : *Description.getArray("notSelfContained"))
    Pragmas.NonSelfContainedFiles.insert(
        FS->status(Includes.getRealPath(HeaderID(*ID.getAsInteger())))
            ->getUniqueID());
  for (const json::Value &Value : *Description.getArray("mainFileIncludes")) {
    const json::Object &Object = *Value.getAsObject();
    Inclusion &Inc = Includes.MainFileIncludes.emplace_back();
    Inc.Written = Object.getString("written")->str();
    Inc.Resolved = Object.getString("resolved")->str();
    Inc.HashOffset = *Object.getInteger("offset");
    Inc.HashLine = *Object.getInteger("line");
    Inc.Directive = tok::PPKeywordKind(*Object.getInteger("directive"));
    Inc.FileKind = SrcMgr::CharacteristicKind(*Object.getInteger("kind"));
    Inc.HeaderID = *Object.getInteger("id");
    Includes.MainFileIncludesBySpelling[Inc.Written].push_back(
        Includes.MainFileIncludes.size() - 1);
    if (auto Header = tooling::stdlib::Header::named(Inc.Written)) {
      auto &IDs = Includes.StdlibHeaders[*Header];
      if (!llvm::is_contained(IDs, HeaderID(*Inc.HeaderID)))
        IDs.push_back(HeaderID(*Inc.HeaderID));
    }
  }
  for (const json::Value &Path : *Description.getArray("searchPaths"))
    Includes.SearchPathsCanonical.push_back(Path.getAsString()->str());

  Preamble->Pragmas = std::make_shared<const include_cleaner::PragmaIncludes>(
      std::move(Pragmas));
  llvm::SmallString<32> AbsFileName(FileName);
  FS->makeAbsolute(AbsFileName);
  // Only makes things faster, so it may be empty.
  Preamble->StatCache = std::make_shared<PreambleFileStatusCache>(AbsFileName);
  Restored Result{std::move(Preamble), {}};
  if (!Stdlib.empty()) {
    StdlibIndex = Stdlib;
    Result.Indexes.emplace_back(SymbolOrigin::StdLib, std::move(Stdlib));
  }
  Result.Indexes.emplace_back(SymbolOrigin::Preamble, std::move(Index));
  return Result;
}

} // namespace clang::clangd
