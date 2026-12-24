// Entry point for clangd in a web worker.
//
// clangd normally owns a blocking read loop and a set of threads. A worker has
// neither: JS calls clangd_message() once per JSON-RPC message, and clangd runs
// in its synchronous mode (AsyncThreadsCount = 0), so all replies are sent
// before the call returns. Work clangd would do on background threads is
// queued and run by clangd_idle().

#include "ClangdLSPServer.h"
#include "Config.h"
#include "ConfigProvider.h"
#include "PreambleArchive.h"
#include "Protocol.h"
#include "TidyProvider.h"
#include "Transport.h"
#include "support/Logger.h"
#include "support/ThreadsafeFS.h"
#include "support/Threading.h"
#include "clang/Basic/Stack.h"
#include "llvm/Support/Endian.h"
#include "llvm/Support/JSON.h"
#include "llvm/Support/TargetSelect.h"
#include "llvm/Support/Threading.h"
#include "llvm/Support/VirtualFileSystem.h"
#include "llvm/Support/raw_ostream.h"
#include <cerrno>
#include <emscripten/em_js.h>
#include <emscripten/syscalls.h>
#include <memory>
#include <optional>
#include <string>
#include <vector>

EM_JS(void, postToHost, (const char *Data, size_t Size), {
  Module['onLspMessage'](UTF8ToString(Data, Size));
})

// Deeply nested templates and constexpr calls need more stack than a worker has.
// Where the browser supports switching stacks, worker.js replaces this import
// with one that does what clang/lib/Basic/Stack.cpp asks for.
EM_JS(bool, clang_run_on_new_stack, (void *Fn), { return false; })

namespace clang::clangd {
namespace {

constexpr char WorkspaceDir[] = "/workspace";
constexpr char ResourceDir[] = "/usr/lib/clang";

// Serves the packed header archive directly from wasm memory.
class ArchiveFS : public ThreadsafeFS {
public:
  // Archive layout: { u32 path size, u32 data size, path, data, NUL }*
  // The NUL lets clang lex the buffers in place.
  void mount(const char *Data, size_t Size) {
    const char *End = Data + Size;
    while (Data < End) {
      uint32_t PathSize = llvm::support::endian::read32le(Data);
      uint32_t DataSize = llvm::support::endian::read32le(Data + 4);
      llvm::StringRef Path(Data + 8, PathSize);
      llvm::StringRef Contents(Path.end(), DataSize);
      FS->addFileNoOwn(Path, /*ModificationTime=*/0,
                       llvm::MemoryBufferRef(Contents, Path));
      Data = Contents.end() + 1;
    }
  }

private:
  // Sharing one instance is fine: there are no threads, and every caller uses
  // the same working directory.
  llvm::IntrusiveRefCntPtr<llvm::vfs::FileSystem> viewImpl() const override {
    return FS;
  }

  llvm::IntrusiveRefCntPtr<llvm::vfs::InMemoryFileSystem> FS =
      llvm::makeIntrusiveRefCnt<llvm::vfs::InMemoryFileSystem>();
};

class HostTransport : public Transport {
public:
  void notify(llvm::StringRef Method, llvm::json::Value Params) override {
    send(llvm::json::Object{{"method", Method}, {"params", std::move(Params)}});
  }
  void call(llvm::StringRef Method, llvm::json::Value Params,
            llvm::json::Value ID) override {
    send(llvm::json::Object{{"id", std::move(ID)},
                            {"method", Method},
                            {"params", std::move(Params)}});
  }
  void reply(llvm::json::Value ID,
             llvm::Expected<llvm::json::Value> Result) override {
    if (Result) {
      send(llvm::json::Object{{"id", std::move(ID)},
                              {"result", std::move(*Result)}});
      return;
    }
    ErrorCode Code = ErrorCode::UnknownErrorCode;
    std::string Message;
    llvm::handleAllErrors(
        Result.takeError(),
        [&](const LSPError &E) {
          Code = E.Code;
          Message = E.Message;
        },
        [&](const llvm::ErrorInfoBase &E) { Message = E.message(); });
    send(llvm::json::Object{
        {"id", std::move(ID)},
        {"error", llvm::json::Object{{"code", static_cast<int>(Code)},
                                     {"message", std::move(Message)}}}});
  }

  // There is no loop: remember the handler and hand control back to JS.
  llvm::Error loop(MessageHandler &H) override {
    Handler = &H;
    return llvm::Error::success();
  }

  void dispatch(llvm::json::Object Message) {
    auto Take = [&](llvm::StringRef Key) -> std::optional<llvm::json::Value> {
      if (llvm::json::Value *V = Message.get(Key))
        return std::move(*V);
      return std::nullopt;
    };
    std::optional<llvm::json::Value> ID = Take("id");
    if (auto Method = Message.getString("method")) {
      llvm::json::Value Params = Take("params").value_or(nullptr);
      if (ID)
        Handler->onCall(*Method, std::move(Params), std::move(*ID));
      else
        Handler->onNotify(*Method, std::move(Params));
    } else if (ID) {
      if (const llvm::json::Object *Err = Message.getObject("error"))
        Handler->onReply(
            std::move(*ID),
            llvm::make_error<LSPError>(
                Err->getString("message").value_or("").str(),
                static_cast<ErrorCode>(Err->getInteger("code").value_or(0))));
      else
        Handler->onReply(std::move(*ID), Take("result").value_or(nullptr));
    }
  }

private:
  void send(llvm::json::Object Message) {
    Message["jsonrpc"] = "2.0";
    std::string Text;
    llvm::raw_string_ostream(Text) << llvm::json::Value(std::move(Message));
    postToHost(Text.data(), Text.size());
  }

  MessageHandler *Handler = nullptr;
};

// Everything lives until the worker is terminated, so it is never freed.
struct Session {
  Session() : Logger(llvm::errs(), clangd::Logger::Error), Logging(Logger) {
    std::vector<TidyProvider> Providers;
    Providers.push_back(provideEnvironment());
    Providers.push_back(provideDefaultChecks());
    Providers.push_back(disableUnusableChecks());
    Tidy = combine(std::move(Providers));
  }

  StreamLogger Logger;
  LoggingSession Logging;
  TidyProvider Tidy;
  HostTransport Transport;
  std::optional<ClangdLSPServer> Server;
};

ArchiveFS &archiveFS() {
  static auto &FS = *new ArchiveFS();
  return FS;
}

PreambleArchive &preambleArchive() {
  static auto &Archive = *new PreambleArchive();
  return Archive;
}

Session *TheSession = nullptr;

} // namespace
} // namespace clang::clangd

// LLVM leaves this undefined when built without threads. Only the background
// index, which is disabled, would call it.
llvm::SetThreadPriorityResult llvm::set_thread_priority(ThreadPriority) {
  return SetThreadPriorityResult::FAILURE;
}

// Emscripten's stubs for these claim success, after which clang would write to
// files that do not exist, e.g. to the module cache with -fmodules.
extern "C" {
int __syscall_openat(int, const char *, int, ...) { return -ENOENT; }
int __syscall_mkdirat(int, const char *, mode_t) { return -ENOENT; }
int __syscall_stat64(const char *, struct stat *) { return -ENOENT; }
int __syscall_lstat64(const char *, struct stat *) { return -ENOENT; }
int __syscall_newfstatat(int, const char *, struct stat *, int) {
  return -ENOENT;
}
}

using namespace clang::clangd;

extern "C" {

// Adds a header archive to the file system. The memory is kept.
void clangd_mount(const char *Data, size_t Size) {
  archiveFS().mount(Data, Size);
}

// Provides what an earlier session passed to onPreamble(), which clangd uses if
// it fits the program. Takes ownership of the malloc'ed memory.
void clangd_set_saved_preamble(char *Data, size_t Size) {
  preambleArchive().setSaved(Data, Size);
}

void clangd_start() {
  clang::noteBottomOfStack();
  // Needed by the driver to look up the target; there are no code generators.
  llvm::InitializeAllTargetInfos();
  // Some options make the driver print. Without a file system, fstat() does not
  // say how large the buffer should be, and it would be of a random size.
  llvm::outs().SetUnbuffered();

  TheSession = new Session();
  PreambleStore::Instance = &preambleArchive();
  ClangdLSPServer::Options Opts;
  Opts.AsyncThreadsCount = 0;
  // Flags arrive through initializationOptions.fallbackFlags. Looking for
  // compile_commands.json would need a watcher thread and there is none to find.
  Opts.UseDirBasedCDB = false;
  Opts.StorePreamblesInMemory = true;
  Opts.BuildDynamicSymbolIndex = true;
  Opts.BackgroundIndex = false;
  Opts.WorkspaceRoot = WorkspaceDir;
  Opts.ResourceDir = ResourceDir;
  Opts.CodeComplete.Limit = 100;
  // clangd 18 did this for clients with signature help, i.e. for our editor.
  Opts.CodeComplete.BundleOverloads = true;
  Opts.ClangTidyProvider = TheSession->Tidy;
  Opts.TweakFilter = [](const Tweak &T) { return !T.hidden(); };
  TheSession->Server.emplace(TheSession->Transport, archiveFS(), Opts);
  TheSession->Server->run();
}

// Handles one JSON-RPC message; takes ownership of the malloc'ed string.
void clangd_message(char *Text) {
  clang::noteBottomOfStack(/*ForceSet=*/true);
  auto Message = llvm::json::parse(Text);
  free(Text);
  if (!Message) {
    elog("JSON parse error: {0}", Message.takeError());
    return;
  }
  if (llvm::json::Object *O = Message->getAsObject())
    TheSession->Transport.dispatch(std::move(*O));
}

// Runs one deferred background task. Returns whether there was one.
bool clangd_idle() {
  clang::noteBottomOfStack(/*ForceSet=*/true);
  return runDeferredTask();
}
}
