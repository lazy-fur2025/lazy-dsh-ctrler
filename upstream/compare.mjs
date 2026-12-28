// Offline behavior fixtures. Upstream sends only to local in-memory test doubles.
import assert from "node:assert/strict";
import {mouseGain} from "./tailremote/web/input-touch.js";
import {installSoftKeyboard} from "./tailremote/web/input-soft-keyboard.js";
for (const [width,speed,expected] of [[350,0,1],[1200,2,2.3],[800,.62,1.7]]) {
    assert(Math.abs(mouseGain(width,speed)-expected)<1e-6);
}
console.log("PASS upstream-pointer-gain");
const events={}, output=[];
const field={value:"",addEventListener(name,cb){events[name]=cb;},focus(){events.focus();}};
const k=installSoftKeyboard({
    softKeyboard:field,latched:new Set(),send:e=>output.push(e.text),keyTap:key=>output.push(key)
});
k.openSoftKeyboard();
assert.equal(field.value,"\u200b");
field.value+="ni";events.input({isComposing:true});
assert.equal(output.length,0);
field.value="\u200b你好😸";events.input({isComposing:false});
assert.deepEqual(output,["你好😸"]);
console.log("PASS upstream-composition-and-emoji");
events.beforeinput({inputType:"deleteContentBackward",cancelable:true,preventDefault(){}});
assert.equal(output[1],"Backspace");
console.log("PASS upstream-delete");
events.blur();
field.value="\u200bX";events.input({inputType:"insertFromComposition"});
assert.equal(output.length,2);
console.log("PASS upstream-blur-cancels-composition");
