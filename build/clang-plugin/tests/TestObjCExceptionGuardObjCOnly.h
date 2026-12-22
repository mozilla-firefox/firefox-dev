#ifndef TestObjCExceptionGuardObjCOnly_h
#define TestObjCExceptionGuardObjCOnly_h

#ifndef __OBJC__
#  error "This header is only for Objective-C++ code."
#endif

void ObjCOnlyFunctionDefinedHere();
void ObjCOnlyFunctionDefinedElsewhere();

class ObjCOnlyBase {
 public:
  virtual void Run();
};

#endif
