/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

#ifndef ObjCExceptionGuardChecker_h_
#define ObjCExceptionGuardChecker_h_

#include "plugin.h"

// Enforces the Objective C exception guard policy from bug 1693392: C++
// functions, methods and lambdas in Objective-C++ code that plain C++ code can
// call must not let Objective C exceptions out.
class ObjCExceptionGuardChecker : public BaseCheck {
public:
  ObjCExceptionGuardChecker(StringRef CheckName,
                            ContextType *Context = nullptr)
      : BaseCheck(CheckName, Context) {}
  void registerMatchers(MatchFinder *AstMatcher) override;
  void check(const MatchFinder::MatchResult &Result) override;
  bool isLanguageVersionSupported(const LangOptions &LangOpts) const override {
    return LangOpts.CPlusPlus && LangOpts.ObjC;
  }
};

#endif
