/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

#include "OpenVRSteamFrameMapper.h"

#include "VRSession.h"
#include "moz_external_vr.h"

namespace mozilla::gfx {

void OpenVRSteamFrameMapper::UpdateButtons(VRControllerState& aControllerState,
                                           ControllerInfo& aControllerInfo) {
  mNumButtons = mNumAxes = 0;
  // Button 0: Trigger
  GetTriggerValueFromAction(aControllerState,
                            aControllerInfo.mActionTrigger_Value);
  // Button 1: Grip
  GetButtonValueFromAction(aControllerState,
                           aControllerInfo.mActionGrip_Pressed,
                           aControllerInfo.mActionGrip_Touched);
  // Button 2: Thumbstick
  GetButtonValueFromAction(aControllerState,
                           aControllerInfo.mActionThumbstick_Pressed,
                           aControllerInfo.mActionThumbstick_Touched);

  if (aControllerInfo.mIsLeft) {
    // The left controller's D-pad mirrors the right controller's face buttons.
    // Button 3: A / D-pad down
    GetButtonValueFromAction(aControllerState,
                             aControllerInfo.mActionDpadDown_Pressed,
                             aControllerInfo.mActionDpadDown_Touched);
    // Button 4: B / D-pad right
    GetButtonValueFromAction(aControllerState,
                             aControllerInfo.mActionDpadRight_Pressed,
                             aControllerInfo.mActionDpadRight_Touched);
    // Button 5: X / D-pad left
    GetButtonValueFromAction(aControllerState,
                             aControllerInfo.mActionDpadLeft_Pressed,
                             aControllerInfo.mActionDpadLeft_Touched);
    // Button 6: Y / D-pad up
    GetButtonValueFromAction(aControllerState,
                             aControllerInfo.mActionDpadUp_Pressed,
                             aControllerInfo.mActionDpadUp_Touched);
  } else {
    // Button 3: A
    GetButtonValueFromAction(aControllerState, aControllerInfo.mActionA_Pressed,
                             aControllerInfo.mActionA_Touched);
    // Button 4: B
    GetButtonValueFromAction(aControllerState, aControllerInfo.mActionB_Pressed,
                             aControllerInfo.mActionB_Touched);
    // Button 5: X
    GetButtonValueFromAction(aControllerState, aControllerInfo.mActionX_Pressed,
                             aControllerInfo.mActionX_Touched);
    // Button 6: Y
    GetButtonValueFromAction(aControllerState, aControllerInfo.mActionY_Pressed,
                             aControllerInfo.mActionY_Touched);
  }

  // Button 7: Bumper
  GetButtonValueFromAction(aControllerState,
                           aControllerInfo.mActionBumper_Pressed,
                           aControllerInfo.mActionBumper_Pressed);
  // Button 8: Menu / View
  GetButtonValueFromAction(aControllerState,
                           aControllerInfo.mActionMenu_Pressed,
                           aControllerInfo.mActionMenu_Touched);
  // Button 9: System
  GetButtonValueFromAction(aControllerState,
                           aControllerInfo.mActionSystem_Pressed,
                           aControllerInfo.mActionSystem_Touched);

  // Axis 0, 1: Thumbstick
  GetAxisValueFromAction(aControllerState,
                         aControllerInfo.mActionThumbstick_Analog);

  aControllerState.numButtons = mNumButtons;
  aControllerState.numAxes = mNumAxes;
}

}  // namespace mozilla::gfx
