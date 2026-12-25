/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

/*

   Tracks command updaters for a window root, see
   nsPIWindowRoot::CommandDispatcher().

*/

#ifndef nsXULCommandDispatcher_h_
#define nsXULCommandDispatcher_h_

#include "mozilla/RefPtr.h"
#include "nsCOMPtr.h"
#include "nsCycleCollectionParticipant.h"
#include "nsIDOMXULCommandDispatcher.h"
#include "nsString.h"
#include "nsTArray.h"
#include "nsWeakReference.h"

class nsPIDOMWindowOuter;
class nsPIWindowRoot;

namespace mozilla::dom {
class Element;
}  // namespace mozilla::dom

class nsXULCommandDispatcher : public nsIDOMXULCommandDispatcher,
                               public nsSupportsWeakReference {
  using Element = mozilla::dom::Element;

 public:
  explicit nsXULCommandDispatcher(nsPIWindowRoot* aRoot);

  // nsISupports
  NS_DECL_CYCLE_COLLECTING_ISUPPORTS
  NS_DECL_CYCLE_COLLECTION_CLASS_AMBIGUOUS(nsXULCommandDispatcher,
                                           nsIDOMXULCommandDispatcher)

  // nsIDOMXULCommandDispatcher interface
  NS_DECL_NSIDOMXULCOMMANDDISPATCHER

  void Disconnect();

 protected:
  virtual ~nsXULCommandDispatcher();

  Element* GetRootFocusedContentAndWindow(nsPIDOMWindowOuter** aWindow);
  nsresult MoveFocusIntoSubtree(Element*, bool aForward);

  // The window root that owns us.
  nsCOMPtr<nsPIWindowRoot> mRoot;

  class Updater {
   public:
    Updater(Element* aElement, const nsAString& aEvents,
            const nsAString& aTargets);

    RefPtr<Element> mElement;
    nsString mEvents;
    nsString mTargets;
    Updater* mNext;
  };

  Updater* mUpdaters;

  bool Matches(const nsString& aList, const nsAString& aElement);

  bool mLocked;
  nsTArray<nsString> mPendingUpdates;
};

#endif  // nsXULCommandDispatcher_h_
