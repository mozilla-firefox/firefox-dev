/* Any copyright is dedicated to the Public Domain.
   http://creativecommons.org/publicdomain/zero/1.0/ */

"use strict";

// Tests that the key database can be used when the path of the profile exceeds
// MAX_PATH on Windows.

const MAX_PATH = 260;

function getShortPathLength(path) {
  let kernel32 = ctypes.open("kernel32.dll");
  try {
    let getShortPathName = kernel32.declare(
      "GetShortPathNameW",
      ctypes.winapi_abi,
      ctypes.uint32_t,
      ctypes.char16_t.ptr,
      ctypes.char16_t.ptr,
      ctypes.uint32_t
    );
    let buffer = ctypes.char16_t.array(1024)();
    Assert.greater(getShortPathName(`\\\\?\\${path}`, buffer, 1024), 0);
    return buffer.readString().length - 4;
  } finally {
    kernel32.close();
  }
}

add_task(function test_long_profile_path() {
  let profile = new FileUtils.File(
    Services.env.get("XPCSHELL_TEST_PROFILE_DIR")
  );
  profile.append("a".repeat(150));
  profile.append("b".repeat(150));
  profile.create(Ci.nsIFile.DIRECTORY_TYPE, 0o700);
  Assert.greater(profile.path.length, MAX_PATH);

  if (getShortPathLength(profile.path) >= MAX_PATH - 12) {
    info("The volume doesn't have 8.3 names, which NSS needs for long paths");
    return;
  }

  let provider = {
    getFile(prop, persistent) {
      if (prop != "ProfD") {
        throw Components.Exception("", Cr.NS_ERROR_FAILURE);
      }
      persistent.value = true;
      return profile.clone();
    },
    QueryInterface: ChromeUtils.generateQI(["nsIDirectoryServiceProvider"]),
  };
  Services.dirsvc.registerProvider(provider);

  let sdr = Cc["@mozilla.org/security/sdr;1"].getService(
    Ci.nsISecretDecoderRing
  );
  Assert.equal(sdr.decryptString(sdr.encryptString("secret")), "secret");

  for (let name of ["cert9.db", "key4.db"]) {
    let file = profile.clone();
    file.append(name);
    Assert.greater(file.fileSize, 0, `${name} is in the profile`);
  }
});
