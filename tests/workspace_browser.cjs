const { chromium } = require('playwright-core');
const assert = require('node:assert/strict');
const { randomUUID } = require('node:crypto');

(async () => {
    const origin = process.env.MEDIRAG_TEST_BASE || "http://127.0.0.1:38080";
    assert.ok(origin.startsWith("http://127.0.0.1:"));
    const email = "browser-"+randomUUID()+"@example.test";
    const password = "Synthetic-test-only-1234";
    const registration = await fetch(origin+"/api/auth/register",{method:"POST",headers:{"Content-Type":"application/json"},
      body:JSON.stringify({email,password,firstName:"Synthetic",lastName:"Browser",role:"PATIENT"})});
    assert.equal(registration.status,201);
    const browser = await chromium.launch({executablePath:process.env.MEDIRAG_TEST_CHROME || "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",headless:true});
    try {
      const page = await browser.newPage();
      const errors=[];
      page.on("pageerror",error=>errors.push(error.message));
      await page.goto(origin+"/workspace/index.html");
      await page.getByLabel("Email").fill(email);
      await page.getByLabel("Password").fill(password);
      await page.getByRole("button",{name:"Sign in"}).click();
      await page.getByText("Daily usage (UTC)",{exact:false}).waitFor();
      console.log("PASS browser sign-in and quota visibility");
      await page.locator("#files").setInputFiles({name:"synthetic-browser.txt",mimeType:"text/plain",
        buffer:Buffer.from("Report date: 2026-12-01\nSynthetic marker ALPHA laboratory results and fictional documentation.\nGlucose 108 mg/dL 70-99 H")});
      await page.getByText("COMPLETED · READY",{exact:false}).waitFor({timeout:30000});
      await page.getByRole("checkbox").check();
      await page.getByRole("button",{name:"Start conversation"}).click();
      await page.getByLabel("Question").fill("What does the synthetic ALPHA report state?");
      await page.getByRole("button",{name:"Ask",exact:true}).click();
      await page.getByText("ANSWERED",{exact:true}).waitFor({timeout:30000});
      await page.getByText("NATIVE_TEXT · synthetic-browser.txt",{exact:true}).waitFor();
      console.log("PASS browser upload to cited answer workflow");
      await page.getByRole("button",{name:"Printed values"}).click();
      await page.getByText("Glucose · 108 · mg/dL · 70-99 · H",{exact:false}).waitFor();
      console.log("PASS browser structured values");
      const popupPromise=page.waitForEvent("popup");
      await page.getByRole("button",{name:"Open original"}).click();
      const popup=await popupPromise;
      await popup.waitForURL(url => url.hostname === "127.0.0.1" && url.searchParams.has("X-Amz-Signature"),{timeout:15000});
      await popup.close();
      console.log("PASS browser citation opens signed original source");
      page.once("dialog",dialog=>dialog.accept());
      await page.locator("#docs").getByRole("button",{name:"Delete"}).click();
      await page.locator("#docs").getByText("synthetic-browser.txt",{exact:true}).waitFor({state:"hidden",timeout:30000});
      await page.locator("#sources").getByText("synthetic-browser.txt",{exact:true}).waitFor({state:"hidden",timeout:30000});
      await page.getByRole("button",{name:"Sign out"}).click();
      await page.getByRole("button",{name:"Sign in"}).waitFor();
      assert.equal(await page.evaluate(()=>localStorage.length),0);
      assert.deepEqual(errors,[]);
      console.log("PASS browser deletion, sign-out, no local token storage or script errors");
      console.log("RESULT 5 passed");
    } finally { await browser.close(); }
})().catch(error=>{console.error(error);process.exitCode=1;});
