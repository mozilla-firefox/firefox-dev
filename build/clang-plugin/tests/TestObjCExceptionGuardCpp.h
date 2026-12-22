#ifndef TestObjCExceptionGuardCpp_h
#define TestObjCExceptionGuardCpp_h

void CppHeaderFunction();
void CppHeaderFunctionGuarded();
void CallsFileLocal();
void CallsFileLocalGuarded();
void CallsObjCOnlyFunctionDefinedElsewhere();
void CallsObjCOnlyFunctionDefinedHere();
void RethrowIsNotAGuard();
void HasLambda();

#ifdef __OBJC__
@class NSObject;
void TakesObjCObject(NSObject* aObject);
NSObject* ReturnsObjCObject();
#endif

class CppBase {
 public:
  virtual void Run();
};

#endif
