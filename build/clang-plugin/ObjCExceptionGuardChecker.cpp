/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

#include "ObjCExceptionGuardChecker.h"
#include "CustomMatchers.h"

// Gecko compiles .cpp files without exception support, so an Objective C
// exception that unwinds through a C++ frame skips that frame's destructors.
// The policy: Objective C methods and blocks may throw. A C++ function, method
// or lambda in Objective-C++ code must not throw, unless
//   1. it has an Objective C type in its signature, or
//   2. it is declared only in its .mm file (internal linkage, or all
//      declarations in .mm files), or
//   3. it is declared in an Objective-C-only header: a header with an
//      unconditional @interface, @protocol, @class or @implementation and no
//      __OBJC__ test, or a header with the marker
//        #ifndef __OBJC__
//        #  error "This header is only for Objective-C++ code."
//        #endif
// The exemptions never apply to lambdas, to functions whose address is taken,
// or to virtual methods that override a method declared in a header that is
// not Objective-C-only.
//
// A function that must not throw needs an @try/@catch guard around every
// throwing call: Objective C messages, literals, subscripts, property accesses,
// for-in loops, @throw, and calls to functions that may throw and can let an
// exception out. This check only sees one translation unit, so a call to a
// function that may throw and is defined in another file counts as throwing.

namespace {

struct AllowedFunction {
  const char *Path;
  const char *Name;
};

const AllowedFunction Allowlist[] = {
#define ALLOW(path, name) {path, name},
#include "ObjCExceptionGuardAllowlist.inc"
#undef ALLOW
    {nullptr, nullptr}};

enum class Reason {
  MayThrow,
  Lambda,
  AddressTaken,
  OverridesCppMethod,
  DeclaredInCppHeader,
};

StringRef trimLeft(StringRef S) { return S.ltrim(" \t"); }

bool startsWithWord(StringRef S, StringRef Word) {
  if (!S.consume_front(Word)) {
    return false;
  }
  return S.empty() || !(isalnum(S[0]) || S[0] == '_');
}

// Removes /* */ and // comments, keeping line breaks.
std::string stripComments(StringRef Text) {
  std::string Out;
  Out.reserve(Text.size());
  for (size_t I = 0; I < Text.size(); ++I) {
    if (Text[I] == '/' && I + 1 < Text.size() && Text[I + 1] == '*') {
      size_t End = Text.find("*/", I + 2);
      if (End == StringRef::npos) {
        break;
      }
      for (size_t J = I; J < End; ++J) {
        if (Text[J] == '\n') {
          Out += '\n';
        }
      }
      I = End + 1;
    } else if (Text[I] == '/' && I + 1 < Text.size() && Text[I + 1] == '/') {
      size_t End = Text.find('\n', I);
      if (End == StringRef::npos) {
        break;
      }
      I = End - 1;
    } else {
      Out += Text[I];
    }
  }
  return Out;
}

// Returns the directive name of a preprocessor line ("ifndef" for
// "#  ifndef X"), and the rest of the line in Rest.
StringRef directive(StringRef Line, StringRef &Rest) {
  Line = trimLeft(Line);
  if (!Line.consume_front("#")) {
    return "";
  }
  Line = trimLeft(Line);
  size_t End = Line.find_first_of(" \t");
  StringRef Name = Line.substr(0, End);
  Rest = End == StringRef::npos ? "" : Line.substr(End).trim();
  return Name;
}

bool isObjCOnlyHeaderText(StringRef Buffer) {
  std::string Text = stripComments(Buffer);
  SmallVector<StringRef, 0> Lines;
  StringRef(Text).split(Lines, '\n');
  bool HasObjCSyntax = false;
  for (size_t I = 0; I < Lines.size(); ++I) {
    StringRef Rest;
    if (directive(Lines[I], Rest) == "ifndef" && Rest == "__OBJC__") {
      for (size_t J = I + 1; J < Lines.size(); ++J) {
        if (Lines[J].trim().empty()) {
          continue;
        }
        if (directive(Lines[J], Rest) == "error") {
          return true;
        }
        break;
      }
    }
    StringRef L = trimLeft(Lines[I]);
    if (startsWithWord(L, "@interface") || startsWithWord(L, "@protocol") ||
        startsWithWord(L, "@class") || startsWithWord(L, "@implementation")) {
      HasObjCSyntax = true;
    }
  }
  return HasObjCSyntax && Text.find("__OBJC__") == std::string::npos;
}

bool isObjCType(QualType T) {
  T = T.getCanonicalType();
  if (const auto *R = T->getAs<ReferenceType>()) {
    T = R->getPointeeType().getCanonicalType();
  }
  return T->isObjCObjectPointerType() || T->isBlockPointerType();
}

bool hasObjCSignature(const FunctionDecl *F) {
  if (isObjCType(F->getReturnType())) {
    return true;
  }
  for (const ParmVarDecl *P : F->parameters()) {
    if (isObjCType(P->getType())) {
      return true;
    }
  }
  return false;
}

bool isLambdaCallOperator(const FunctionDecl *F) {
  const auto *M = dyn_cast<CXXMethodDecl>(F);
  return M && M->getParent()->isLambda();
}

void collectOverridden(const CXXMethodDecl *M,
                       SmallVectorImpl<const CXXMethodDecl *> &Out) {
  for (const CXXMethodDecl *O : M->overridden_methods()) {
    Out.push_back(O);
    collectOverridden(O, Out);
  }
}

std::string objCMethodName(const ObjCMethodDecl *M) {
  std::string Class = "?";
  if (const ObjCInterfaceDecl *I = M->getClassInterface()) {
    Class = I->getNameAsString();
  }
  return (M->isInstanceMethod() ? "-[" : "+[") + Class + " " +
         M->getSelector().getAsString() + "]";
}

std::string functionName(const FunctionDecl *F) {
  if (!isLambdaCallOperator(F)) {
    return F->getQualifiedNameAsString();
  }
  const DeclContext *DC = cast<CXXMethodDecl>(F)->getParent()->getDeclContext();
  for (; DC; DC = DC->getParent()) {
    if (const auto *Outer = dyn_cast<FunctionDecl>(DC)) {
      return "lambda in " + functionName(Outer);
    }
    if (const auto *Outer = dyn_cast<ObjCMethodDecl>(DC)) {
      return "lambda in " + objCMethodName(Outer);
    }
  }
  return "lambda";
}

class Analysis {
public:
  explicit Analysis(ASTContext &Ctx) : Ctx(Ctx), SM(Ctx.getSourceManager()) {}

  ASTContext &Ctx;
  const SourceManager &SM;
  std::vector<const FunctionDecl *> Definitions;
  llvm::DenseSet<const FunctionDecl *> AddressTaken;

  FileID fileOf(const Decl *D) const {
    return SM.getFileID(SM.getExpansionLoc(D->getLocation()));
  }

  StringRef realPath(FileID FID) {
    auto It = RealPaths.find(FID);
    if (It != RealPaths.end()) {
      return It->second;
    }
    SmallString<1024> Path;
    if (OptionalFileEntryRef Entry = SM.getFileEntryRefForID(FID)) {
      if (sys::fs::real_path(Entry->getName(), Path)) {
        Path = Entry->getName();
      }
    }
    return RealPaths[FID] = std::string(Path);
  }

  bool isObjCOnlyFile(FileID FID) {
    auto It = ObjCOnly.find(FID);
    if (It != ObjCOnly.end()) {
      return It->second;
    }
    StringRef Path = realPath(FID);
    bool Result = Path.ends_with(".mm") || Path.ends_with(".m") ||
                  isObjCOnlyHeaderText(SM.getBufferData(FID));
    return ObjCOnly[FID] = Result;
  }

  bool isFirstParty(const Decl *D) {
    return D->getLocation().isValid() && !ASTIsInSystemHeader(Ctx, *D) &&
           !inThirdPartyPath(D, &Ctx);
  }

  // Whether a definition is in first-party code and not in a gtest, judged by
  // its own location rather than by its first declaration.
  bool isCheckedDefinition(const FunctionDecl *F) {
    SourceLocation Loc = SM.getExpansionLoc(F->getLocation());
    if (Loc.isInvalid() || SM.isInSystemHeader(Loc) ||
        inThirdPartyPath(Loc, SM)) {
      return false;
    }
    StringRef Path = realPath(SM.getFileID(Loc));
    return !Path.contains("/gtest/");
  }

  bool isDeclaredOnlyInMmFiles(const FunctionDecl *F) {
    for (const FunctionDecl *D : F->redecls()) {
      StringRef Path = realPath(fileOf(D));
      if (!Path.ends_with(".mm") && !Path.ends_with(".m")) {
        return false;
      }
    }
    return true;
  }

  Reason mustNotThrowReason(const FunctionDecl *F) {
    if (isLambdaCallOperator(F)) {
      return Reason::Lambda;
    }
    if (hasObjCSignature(F)) {
      return Reason::MayThrow;
    }
    const FunctionDecl *Canonical = F->getCanonicalDecl();
    if (AddressTaken.count(Canonical)) {
      return Reason::AddressTaken;
    }
    const auto *M = dyn_cast<CXXMethodDecl>(F);
    if (M && M->isVirtual()) {
      SmallVector<const CXXMethodDecl *, 4> Overridden;
      collectOverridden(M, Overridden);
      if (!Overridden.empty()) {
        for (const CXXMethodDecl *O : Overridden) {
          if (!isObjCOnlyFile(fileOf(O->getCanonicalDecl()))) {
            return Reason::OverridesCppMethod;
          }
        }
        return Reason::MayThrow;
      }
      return isObjCOnlyFile(fileOf(Canonical)) ? Reason::MayThrow
                                               : Reason::DeclaredInCppHeader;
    }
    if (!F->isExternallyVisible() || isObjCOnlyFile(fileOf(Canonical))) {
      return Reason::MayThrow;
    }
    return Reason::DeclaredInCppHeader;
  }

  bool mustNotThrow(const FunctionDecl *F) {
    return mustNotThrowReason(F) != Reason::MayThrow;
  }

  // Whether a call to F can throw.
  bool callThrows(const FunctionDecl *F);

  // Unguarded throwing sites in the body of F. Stops after the first one if
  // FirstOnly.
  SmallVector<SourceLocation, 4> unguardedSites(const FunctionDecl *F,
                                                bool FirstOnly);

  bool isAllowed(const FunctionDecl *F) {
    StringRef Path = realPath(fileOf(F));
    std::string Name = functionName(F);
    for (const AllowedFunction *A = Allowlist; A->Path; ++A) {
      if (Name == A->Name && Path.ends_with(A->Path) &&
          Path.drop_back(strlen(A->Path)).ends_with("/")) {
        return true;
      }
    }
    return false;
  }

private:
  bool letsExceptionOut(const FunctionDecl *Def) {
    auto It = LetsOut.find(Def);
    if (It != LetsOut.end()) {
      return It->second;
    }
    // Assume no for recursive calls.
    LetsOut[Def] = false;
    bool Result = !unguardedSites(Def, true).empty();
    LetsOut[Def] = Result;
    return Result;
  }

  llvm::DenseMap<FileID, bool> ObjCOnly;
  llvm::DenseMap<FileID, std::string> RealPaths;
  llvm::DenseMap<const FunctionDecl *, bool> LetsOut;
};

// Collects function definitions, lambdas, and functions whose address is
// taken.
class Collector : public RecursiveASTVisitor<Collector> {
public:
  explicit Collector(Analysis &A) : A(A) {}

  bool shouldVisitTemplateInstantiations() const { return false; }

  bool VisitFunctionDecl(FunctionDecl *F) {
    if (F->doesThisDeclarationHaveABody() && !F->isDependentContext() &&
        !F->isImplicit() && !F->isDefaulted() && !isLambdaCallOperator(F)) {
      A.Definitions.push_back(F);
    }
    return true;
  }

  bool VisitLambdaExpr(LambdaExpr *L) {
    CXXMethodDecl *Op = L->getCallOperator();
    if (Op && !Op->isDependentContext() && Op->hasBody()) {
      A.Definitions.push_back(Op);
    }
    return true;
  }

  bool VisitCallExpr(CallExpr *C) {
    if (const auto *Ref =
            dyn_cast<DeclRefExpr>(C->getCallee()->IgnoreParenImpCasts())) {
      CalleeRefs.insert(Ref);
    }
    return true;
  }

  bool VisitDeclRefExpr(DeclRefExpr *E) {
    if (const auto *F = dyn_cast<FunctionDecl>(E->getDecl())) {
      if (!CalleeRefs.count(E)) {
        A.AddressTaken.insert(F->getCanonicalDecl());
      }
    }
    return true;
  }

private:
  Analysis &A;
  llvm::DenseSet<const DeclRefExpr *> CalleeRefs;
};

// Finds the throwing sites in a function body that no guarding @try covers.
// Blocks and lambdas are separate functions and are not entered.
class SiteFinder : public RecursiveASTVisitor<SiteFinder> {
public:
  SiteFinder(Analysis &A, bool FirstOnly) : A(A), FirstOnly(FirstOnly) {}

  SmallVector<SourceLocation, 4> Sites;

  bool shouldVisitTemplateInstantiations() const { return false; }

  bool TraverseBlockExpr(BlockExpr *) { return true; }
  bool TraverseLambdaExpr(LambdaExpr *) { return true; }

  bool TraverseObjCAtTryStmt(ObjCAtTryStmt *S) {
    bool Guard = isGuard(S);
    GuardDepth += Guard;
    TraverseStmt(S->getTryBody());
    for (ObjCAtCatchStmt *Catch : S->catch_stmts()) {
      TraverseStmt(Catch);
    }
    GuardDepth -= Guard;
    TraverseStmt(S->getFinallyStmt());
    return !done();
  }

  bool VisitObjCMessageExpr(ObjCMessageExpr *E) {
    return site(E->getBeginLoc());
  }
  bool VisitObjCPropertyRefExpr(ObjCPropertyRefExpr *E) {
    return site(E->getBeginLoc());
  }
  bool VisitObjCSubscriptRefExpr(ObjCSubscriptRefExpr *E) {
    return site(E->getBeginLoc());
  }
  bool VisitObjCArrayLiteral(ObjCArrayLiteral *E) {
    return site(E->getBeginLoc());
  }
  bool VisitObjCDictionaryLiteral(ObjCDictionaryLiteral *E) {
    return site(E->getBeginLoc());
  }
  bool VisitObjCBoxedExpr(ObjCBoxedExpr *E) { return site(E->getBeginLoc()); }
  bool VisitObjCAtThrowStmt(ObjCAtThrowStmt *S) {
    return site(S->getBeginLoc());
  }
  bool VisitObjCForCollectionStmt(ObjCForCollectionStmt *S) {
    return site(S->getBeginLoc());
  }

  bool VisitCallExpr(CallExpr *C) {
    if (const FunctionDecl *F = C->getDirectCallee()) {
      if (GuardDepth == 0 && A.callThrows(F)) {
        return site(C->getBeginLoc());
      }
    }
    return true;
  }

  bool VisitCXXConstructExpr(CXXConstructExpr *E) {
    if (GuardDepth == 0 && A.callThrows(E->getConstructor())) {
      return site(E->getBeginLoc());
    }
    return true;
  }

  bool VisitVarDecl(VarDecl *V) {
    if (GuardDepth != 0 || !V->hasLocalStorage() || isa<ParmVarDecl>(V)) {
      return true;
    }
    if (const CXXRecordDecl *R = V->getType()->getAsCXXRecordDecl()) {
      if (R->hasDefinition()) {
        if (const CXXDestructorDecl *D = R->getDestructor()) {
          if (A.callThrows(D)) {
            return site(V->getLocation());
          }
        }
      }
    }
    return true;
  }

private:
  bool done() const { return FirstOnly && !Sites.empty(); }

  bool site(SourceLocation Loc) {
    if (GuardDepth == 0) {
      Sites.push_back(Loc);
    }
    return !done();
  }

  // An @try is a guard if one of its @catch clauses accepts NSException (or
  // any object) and does not rethrow.
  static bool isGuard(const ObjCAtTryStmt *S) {
    for (const ObjCAtCatchStmt *Catch : S->catch_stmts()) {
      if (const VarDecl *Param = Catch->getCatchParamDecl()) {
        QualType T = Param->getType().getCanonicalType();
        const auto *P = T->getAs<ObjCObjectPointerType>();
        if (!P) {
          continue;
        }
        if (!P->isObjCIdType()) {
          const ObjCInterfaceDecl *I = P->getInterfaceDecl();
          if (!I || I->getName() != "NSException") {
            continue;
          }
        }
      }
      if (!containsThrow(Catch->getCatchBody())) {
        return true;
      }
    }
    return false;
  }

  static bool containsThrow(const Stmt *S) {
    if (!S) {
      return false;
    }
    if (isa<ObjCAtThrowStmt>(S)) {
      return true;
    }
    for (const Stmt *Child : S->children()) {
      if (containsThrow(Child)) {
        return true;
      }
    }
    return false;
  }

  Analysis &A;
  bool FirstOnly;
  unsigned GuardDepth = 0;
};

bool Analysis::callThrows(const FunctionDecl *F) {
  if (F->getBuiltinID()) {
    return false;
  }
  if (const IdentifierInfo *II = F->getIdentifier()) {
    StringRef Name = II->getName();
    if (Name.starts_with("dispatch_") || Name.starts_with("os_") ||
        Name.starts_with("xpc_")) {
      return false;
    }
  }
  if (!isFirstParty(F)) {
    return hasObjCSignature(F);
  }
  if (mustNotThrow(F)) {
    return false;
  }
  const FunctionDecl *Def = nullptr;
  if (F->hasBody(Def) && Def && !Def->isDependentContext()) {
    return letsExceptionOut(Def);
  }
  // A function without a body that is only declared in .mm files is defined
  // outside the tree, for example a private system function.
  if (isDeclaredOnlyInMmFiles(F)) {
    return hasObjCSignature(F);
  }
  return true;
}

SmallVector<SourceLocation, 4> Analysis::unguardedSites(const FunctionDecl *F,
                                                        bool FirstOnly) {
  SiteFinder Finder(*this, FirstOnly);
  if (const auto *Ctor = dyn_cast<CXXConstructorDecl>(F)) {
    for (const CXXCtorInitializer *Init : Ctor->inits()) {
      if (Init->isWritten()) {
        Finder.TraverseStmt(Init->getInit());
      }
    }
  }
  Finder.TraverseStmt(F->getBody());
  return Finder.Sites;
}

} // namespace

void ObjCExceptionGuardChecker::registerMatchers(MatchFinder *AstMatcher) {
  AstMatcher->addMatcher(translationUnitDecl().bind("tu"), this);
}

void ObjCExceptionGuardChecker::check(const MatchFinder::MatchResult &Result) {
  ASTContext &Ctx = *Result.Context;
  const LangOptions &LO = Ctx.getLangOpts();
  if (!LO.CPlusPlus || !LO.ObjC) {
    return;
  }
  Analysis A(Ctx);
  Collector(A).TraverseAST(Ctx);

  for (const FunctionDecl *F : A.Definitions) {
    if (!A.isCheckedDefinition(F)) {
      continue;
    }
    Reason R = A.mustNotThrowReason(F);
    if (R == Reason::MayThrow) {
      continue;
    }
    SmallVector<SourceLocation, 4> Sites = A.unguardedSites(F, false);
    if (Sites.empty() || A.isAllowed(F)) {
      continue;
    }
    std::string Name = functionName(F);
    SourceLocation Loc = isLambdaCallOperator(F)
                             ? cast<CXXMethodDecl>(F)->getParent()->getBeginLoc()
                             : F->getLocation();
    diag(Loc,
         "%0 must not throw Objective C exceptions, but it contains calls "
         "that can throw outside an exception guard",
         DiagnosticIDs::Error)
        << Name;
    const char *Why = nullptr;
    switch (R) {
    case Reason::Lambda:
      Why = "lambdas must not throw, because C++ code can call them";
      break;
    case Reason::AddressTaken:
      Why = "functions whose address is taken must not throw, because C++ "
            "code can call them";
      break;
    case Reason::OverridesCppMethod:
      Why = "it overrides a method that is declared in a header that C++ "
            "code can include";
      break;
    case Reason::DeclaredInCppHeader:
      Why = "it is declared in a header that C++ code can include; mark the "
            "header as Objective-C-only if it is";
      break;
    case Reason::MayThrow:
      break;
    }
    diag(Loc, Why, DiagnosticIDs::Note);
    unsigned Count = 0;
    for (SourceLocation Site : Sites) {
      if (++Count > 3) {
        break;
      }
      diag(Site,
           "this can throw; guard it with NS_OBJC_BEGIN_TRY_ABORT_BLOCK and "
           "NS_OBJC_END_TRY_ABORT_BLOCK, or with @try/@catch if the "
           "exception is expected",
           DiagnosticIDs::Note);
    }
  }
}
