// vikey-voice (voice.vikey.app). Production entry: Apple's root is pinned here and nowhere else.
import { APPLE_ROOT_CA_G3_SHA256 } from "./apple";
import { createHandler } from "./handler";
import { connectOpenAI } from "./upstream";

export default createHandler({ rootFingerprint: APPLE_ROOT_CA_G3_SHA256, connectUpstream: connectOpenAI });
