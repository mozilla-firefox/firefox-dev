#include "TestObjCExceptionGuardCpp.h"
#include "TestObjCExceptionGuardObjCOnly.h"

__attribute__((objc_root_class))
@interface NSObject
- (void)doSomething;
@end

@interface NSException : NSObject
@end

#define NS_OBJC_BEGIN_TRY_ABORT_BLOCK @try {
#define NS_OBJC_END_TRY_ABORT_BLOCK \
  }                                 \
  @catch (NSException * _exn) {     \
    __builtin_trap();               \
  }

NSObject* gObject;

void CppHeaderFunction() { // expected-error {{CppHeaderFunction must not throw Objective C exceptions}} expected-note {{declared in a header that C++ code can include}}
  [gObject doSomething]; // expected-note {{this can throw}}
}

void CppHeaderFunctionGuarded() {
  NS_OBJC_BEGIN_TRY_ABORT_BLOCK
  [gObject doSomething];
  NS_OBJC_END_TRY_ABORT_BLOCK
}

static void FileLocal() { [gObject doSomething]; }

namespace {
void InAnonymousNamespace() { [gObject doSomething]; }
}

void DeclaredOnlyInThisFile();
void DeclaredOnlyInThisFile() { [gObject doSomething]; }

void CallsFileLocal() { // expected-error {{CallsFileLocal must not throw}} expected-note {{declared in a header}}
  FileLocal(); // expected-note {{this can throw}}
  InAnonymousNamespace(); // expected-note {{this can throw}}
  DeclaredOnlyInThisFile(); // expected-note {{this can throw}}
}

void CallsFileLocalGuarded() {
  NS_OBJC_BEGIN_TRY_ABORT_BLOCK
  FileLocal();
  NS_OBJC_END_TRY_ABORT_BLOCK
}

static void FileLocalThatCannotThrow() {}

void ObjCOnlyFunctionDefinedHere() {
  [gObject doSomething];
  FileLocalThatCannotThrow();
}

void CallsObjCOnlyFunctionDefinedHere() { // expected-error {{CallsObjCOnlyFunctionDefinedHere must not throw}} expected-note {{declared in a header}}
  ObjCOnlyFunctionDefinedHere(); // expected-note {{this can throw}}
}

void CallsObjCOnlyFunctionDefinedElsewhere() { // expected-error {{CallsObjCOnlyFunctionDefinedElsewhere must not throw}} expected-note {{declared in a header}}
  ObjCOnlyFunctionDefinedElsewhere(); // expected-note {{this can throw}}
}

void TakesObjCObject(NSObject* aObject) { [aObject doSomething]; }
NSObject* ReturnsObjCObject() {
  [gObject doSomething];
  return gObject;
}

void RethrowIsNotAGuard() { // expected-error {{RethrowIsNotAGuard must not throw}} expected-note {{declared in a header}}
  @try {
    [gObject doSomething]; // expected-note {{this can throw}}
  } @catch (NSException* e) {
    @throw; // expected-note {{this can throw}}
  }
}

void HasLambda() {
  auto lambda = [] { // expected-error {{lambda in HasLambda must not throw}} expected-note {{lambdas must not throw}}
    [gObject doSomething]; // expected-note {{this can throw}}
  };
  NS_OBJC_BEGIN_TRY_ABORT_BLOCK
  lambda();
  NS_OBJC_END_TRY_ABORT_BLOCK
}

static void AddressTaken() { // expected-error {{AddressTaken must not throw}} expected-note {{whose address is taken}}
  [gObject doSomething]; // expected-note {{this can throw}}
}
void (*gFunctionPointer)() = AddressTaken;

class OverridesCpp : public CppBase {
 public:
  void Run() override { // expected-error {{OverridesCpp::Run must not throw}} expected-note {{overrides a method}}
    [gObject doSomething]; // expected-note {{this can throw}}
  }
};

class OverridesObjCOnly : public ObjCOnlyBase {
 public:
  void Run() override { [gObject doSomething]; }
};

@interface Foo : NSObject
@end

@implementation Foo
- (void)doSomething {
  [gObject doSomething];
  ^{
    [gObject doSomething];
  }();
}
@end
