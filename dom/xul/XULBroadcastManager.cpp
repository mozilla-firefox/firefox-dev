/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

#include "XULBroadcastManager.h"

#include "mozilla/Logging.h"
#include "mozilla/dom/DocumentInlines.h"
#include "nsCOMPtr.h"
#include "nsContentUtils.h"
#include "nsXULElement.h"

struct nsAttrNameInfo {
  nsAttrNameInfo(int32_t aNamespaceID, nsAtom* aName, nsAtom* aPrefix)
      : mNamespaceID(aNamespaceID), mName(aName), mPrefix(aPrefix) {}
  nsAttrNameInfo(const nsAttrNameInfo& aOther) = delete;
  nsAttrNameInfo(nsAttrNameInfo&& aOther) = default;

  int32_t mNamespaceID;
  RefPtr<nsAtom> mName;
  RefPtr<nsAtom> mPrefix;
};

static bool CanBroadcast(int32_t aNameSpaceID, nsAtom* aAttribute) {
  // Don't push changes to the |id|, |persist| or |command| attribute.
  if (aNameSpaceID == kNameSpaceID_None) {
    if ((aAttribute == nsGkAtoms::id) || (aAttribute == nsGkAtoms::persist) ||
        (aAttribute == nsGkAtoms::command)) {
      return false;
    }
  }
  return true;
}

namespace mozilla::dom {
static LazyLogModule sXULBroadCastManager("XULBroadcastManager");

class XULBroadcastManager::nsDelayedBroadcastUpdate {
 public:
  nsDelayedBroadcastUpdate(Element* aBroadcaster, Element* aListener)
      : mBroadcaster(aBroadcaster),
        mListener(aListener),
        mSetAttr(false),
        mNeedsAttrChange(false) {}

  nsDelayedBroadcastUpdate(Element* aBroadcaster, Element* aListener,
                           nsAtom* aAttrName, const nsAString& aValue,
                           bool aSetAttr, bool aNeedsAttrChange)
      : mBroadcaster(aBroadcaster),
        mListener(aListener),
        mValue(aValue),
        mAttrName(aAttrName),
        mSetAttr(aSetAttr),
        mNeedsAttrChange(aNeedsAttrChange) {}

  nsDelayedBroadcastUpdate(const nsDelayedBroadcastUpdate& aOther) = delete;
  nsDelayedBroadcastUpdate(nsDelayedBroadcastUpdate&& aOther) = default;

  RefPtr<Element> mBroadcaster;
  RefPtr<Element> mListener;
  nsString mValue;
  RefPtr<nsAtom> mAttrName;
  bool mSetAttr;
  bool mNeedsAttrChange;

  class Comparator {
   public:
    static bool Equals(const nsDelayedBroadcastUpdate& a,
                       const nsDelayedBroadcastUpdate& b) {
      return a.mBroadcaster == b.mBroadcaster && a.mListener == b.mListener &&
             a.mAttrName == b.mAttrName;
    }
  };
};

/* static */
bool XULBroadcastManager::MayNeedListener(const Element& aElement) {
  if (aElement.HasAttr(nsGkAtoms::command) &&
      !(aElement.NodeInfo()->Equals(nsGkAtoms::menuitem, kNameSpaceID_XUL) ||
        aElement.NodeInfo()->Equals(nsGkAtoms::key, kNameSpaceID_XUL))) {
    return true;
  }
  return false;
}

XULBroadcastManager::XULBroadcastManager(Document* aDocument)
    : mDocument(aDocument),
      mHandlingDelayedAttrChange(false),
      mHandlingDelayedBroadcasters(false) {}

XULBroadcastManager::~XULBroadcastManager() = default;

void XULBroadcastManager::DropDocumentReference(void) { mDocument = nullptr; }

void XULBroadcastManager::SynchronizeBroadcastListener(Element* aBroadcaster,
                                                       Element* aListener) {
  if (!nsContentUtils::IsSafeToRunScript()) {
    mDelayedBroadcasters.EmplaceBack(aBroadcaster, aListener);
    MaybeBroadcast();
    return;
  }
  bool notify = mHandlingDelayedBroadcasters;

  uint32_t count = aBroadcaster->GetAttrCount();
  nsTArray<nsAttrNameInfo> attributes(count);
  for (uint32_t i = 0; i < count; ++i) {
    const nsAttrName* attrName = aBroadcaster->GetAttrNameAt(i);
    int32_t nameSpaceID = attrName->NamespaceID();
    nsAtom* name = attrName->LocalName();

    // _Don't_ push the |id|, |ref|, or |persist| attribute's value!
    if (!CanBroadcast(nameSpaceID, name)) continue;

    attributes.AppendElement(
        nsAttrNameInfo(nameSpaceID, name, attrName->GetPrefix()));
  }

  count = attributes.Length();
  while (count-- > 0) {
    int32_t nameSpaceID = attributes[count].mNamespaceID;
    nsAtom* name = attributes[count].mName;
    nsAutoString value;
    if (aBroadcaster->GetAttr(nameSpaceID, name, value)) {
      aListener->SetAttr(nameSpaceID, name, attributes[count].mPrefix, value,
                         notify, IsKnownNewAttr::No);
    }
  }
}

void XULBroadcastManager::AddListenerFor(Element& aBroadcaster,
                                         Element& aListener, ErrorResult& aRv) {
  if (!mDocument) {
    aRv.Throw(NS_ERROR_FAILURE);
    return;
  }

  nsresult rv = nsContentUtils::CheckSameOrigin(mDocument, &aBroadcaster);

  if (NS_FAILED(rv)) {
    aRv.Throw(rv);
    return;
  }

  rv = nsContentUtils::CheckSameOrigin(mDocument, &aListener);

  if (NS_FAILED(rv)) {
    aRv.Throw(rv);
    return;
  }

  auto& entry = mBroadcasterMap.LookupOrInsert(&aBroadcaster);

  // Only add the listener if it's not there already!
  for (size_t i = entry.Length() - 1; i != (size_t)-1; --i) {
    nsCOMPtr<Element> listener = do_QueryReferent(entry[i]);
    if (listener == &aListener) {
      return;
    }
  }

  entry.AppendElement(do_GetWeakReference(&aListener));

  SynchronizeBroadcastListener(&aBroadcaster, &aListener);
}

void XULBroadcastManager::RemoveListenerFor(Element& aBroadcaster,
                                            Element& aListener) {
  auto entry = mBroadcasterMap.Lookup(&aBroadcaster);
  if (entry) {
    for (size_t i = entry->Length() - 1; i != (size_t)-1; --i) {
      nsCOMPtr<Element> listener = do_QueryReferent(entry->ElementAt(i));
      if (listener == &aListener) {
        entry->RemoveElementAt(i);

        if (entry->IsEmpty()) {
          entry.Remove();
        }

        break;
      }
    }
  }
}

void XULBroadcastManager::AttributeChanged(Element* aElement,
                                           int32_t aNameSpaceID,
                                           nsAtom* aAttribute) {
  if (!mDocument) {
    return;
  }
  NS_ASSERTION(aElement->OwnerDoc() == mDocument, "unexpected doc");

  // Synchronize broadcast listeners
  if (CanBroadcast(aNameSpaceID, aAttribute)) {
    auto entry = mBroadcasterMap.Lookup(aElement);

    if (entry) {
      // We've got listeners: push the value.
      nsAutoString value;
      bool attrSet = aElement->GetAttr(aAttribute, value);

      for (size_t i = entry->Length() - 1; i != (size_t)-1; --i) {
        nsCOMPtr<Element> listenerEl = do_QueryReferent(entry->ElementAt(i));
        if (listenerEl) {
          nsAutoString currentValue;
          bool hasAttr = listenerEl->GetAttr(aAttribute, currentValue);
          // We need to update listener only if we're
          // (1) removing an existing attribute,
          // (2) adding a new attribute or
          // (3) changing the value of an attribute.
          bool needsAttrChange =
              attrSet != hasAttr || !value.Equals(currentValue);
          nsDelayedBroadcastUpdate delayedUpdate(aElement, listenerEl,
                                                 aAttribute, value, attrSet,
                                                 needsAttrChange);

          size_t index = mDelayedAttrChangeBroadcasts.IndexOf(
              delayedUpdate, 0, nsDelayedBroadcastUpdate::Comparator());
          if (index != mDelayedAttrChangeBroadcasts.NoIndex) {
            if (mHandlingDelayedAttrChange) {
              NS_WARNING("Broadcasting loop!");
              continue;
            }
            mDelayedAttrChangeBroadcasts.RemoveElementAt(index);
          }

          mDelayedAttrChangeBroadcasts.AppendElement(std::move(delayedUpdate));
        }
      }
    }
  }
}

void XULBroadcastManager::MaybeBroadcast() {
  // Only broadcast when not in an update and when safe to run scripts.
  if (mDocument && mDocument->UpdateNestingLevel() == 0 &&
      (mDelayedAttrChangeBroadcasts.Length() ||
       mDelayedBroadcasters.Length())) {
    if (!nsContentUtils::IsSafeToRunScript()) {
      if (mDocument) {
        nsContentUtils::AddScriptRunner(
            NewRunnableMethod("dom::XULBroadcastManager::MaybeBroadcast", this,
                              &XULBroadcastManager::MaybeBroadcast));
      }
      return;
    }
    if (!mHandlingDelayedAttrChange) {
      mHandlingDelayedAttrChange = true;
      for (uint32_t i = 0; i < mDelayedAttrChangeBroadcasts.Length(); ++i) {
        RefPtr<nsAtom> attrName = mDelayedAttrChangeBroadcasts[i].mAttrName;
        RefPtr<Element> listener = mDelayedAttrChangeBroadcasts[i].mListener;
        if (mDelayedAttrChangeBroadcasts[i].mNeedsAttrChange) {
          const nsString& value = mDelayedAttrChangeBroadcasts[i].mValue;
          if (mDelayedAttrChangeBroadcasts[i].mSetAttr) {
            listener->SetAttr(kNameSpaceID_None, attrName, value, true,
                              IsKnownNewAttr::No);
          } else {
            listener->UnsetAttr(kNameSpaceID_None, attrName, true);
          }
        }
      }
      mDelayedAttrChangeBroadcasts.Clear();
      mHandlingDelayedAttrChange = false;
    }

    uint32_t length = mDelayedBroadcasters.Length();
    if (length) {
      bool oldValue = mHandlingDelayedBroadcasters;
      mHandlingDelayedBroadcasters = true;
      nsTArray<nsDelayedBroadcastUpdate> delayedBroadcasters =
          std::move(mDelayedBroadcasters);
      for (uint32_t i = 0; i < length; ++i) {
        SynchronizeBroadcastListener(delayedBroadcasters[i].mBroadcaster,
                                     delayedBroadcasters[i].mListener);
      }
      mHandlingDelayedBroadcasters = oldValue;
    }
  }
}

nsresult XULBroadcastManager::FindBroadcaster(Element* aElement,
                                              Element** aListener,
                                              nsString& aBroadcasterID,
                                              Element** aBroadcaster) {
  NodeInfo* ni = aElement->NodeInfo();
  *aListener = nullptr;
  *aBroadcaster = nullptr;

  aElement->GetAttr(nsGkAtoms::command, aBroadcasterID);
  // Menuitems and keys deal with the command attribute on their own.
  if (aBroadcasterID.IsEmpty() ||
      ni->Equals(nsGkAtoms::menuitem, kNameSpaceID_XUL) ||
      ni->Equals(nsGkAtoms::key, kNameSpaceID_XUL)) {
    return NS_FINDBROADCASTER_NOT_FOUND;
  }

  *aListener = aElement;
  NS_ADDREF(*aListener);

  // Try to find the broadcaster element in the document.
  Document* doc = aElement->GetComposedDoc();
  if (doc) {
    *aBroadcaster = doc->GetElementById(aBroadcasterID);
  }

  // The broadcaster element is missing.
  if (!*aBroadcaster) {
    return NS_FINDBROADCASTER_NOT_FOUND;
  }

  NS_ADDREF(*aBroadcaster);

  return NS_FINDBROADCASTER_FOUND;
}

nsresult XULBroadcastManager::UpdateListenerHookup(Element* aElement,
                                                   HookupAction aAction) {
  // Resolve a broadcaster hookup.
  nsresult rv;

  nsCOMPtr<Element> listener;
  nsAutoString broadcasterID;
  nsCOMPtr<Element> broadcaster;

  rv = FindBroadcaster(aElement, getter_AddRefs(listener), broadcasterID,
                       getter_AddRefs(broadcaster));
  switch (rv) {
    case NS_FINDBROADCASTER_NOT_FOUND:
      return NS_OK;
    case NS_FINDBROADCASTER_FOUND:
      break;
    default:
      return rv;
  }

  NS_ENSURE_ARG(broadcaster && listener);
  if (aAction == eHookupAdd) {
    ErrorResult domRv;
    AddListenerFor(*broadcaster, *listener, domRv);
    if (domRv.Failed()) {
      return domRv.StealNSResult();
    }
  } else {
    RemoveListenerFor(*broadcaster, *listener);
  }

  // Tell the world we succeeded
  if (MOZ_LOG_TEST(sXULBroadCastManager, LogLevel::Debug)) {
    nsCOMPtr<nsIContent> content = listener;
    NS_ASSERTION(content != nullptr, "not an nsIContent");
    if (!content) {
      return rv;
    }

    nsAutoCString broadcasteridC;
    LossyCopyUTF16toASCII(broadcasterID, broadcasteridC);
    MOZ_LOG(sXULBroadCastManager, LogLevel::Debug,
            ("xul: broadcaster hookup <%s> to %s",
             nsAtomCString(content->NodeInfo()->NameAtom()).get(),
             broadcasteridC.get()));
  }

  return NS_OK;
}

nsresult XULBroadcastManager::AddListener(Element* aElement) {
  return UpdateListenerHookup(aElement, eHookupAdd);
}

nsresult XULBroadcastManager::RemoveListener(Element* aElement) {
  return UpdateListenerHookup(aElement, eHookupRemove);
}

}  // namespace mozilla::dom
