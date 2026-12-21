"use strict";
const el = id => document.getElementById(id);
const base = "/api/diagnostics";
let token = "", epoch = 0, conversation = null, activeRequest = null, selected = new Set(), documents = [];
let retryRequest = null, lastRefresh = 0, pollActive = false;
const status = text => { el("status").textContent = text; };
function node(tag, text, className) {
    const item = document.createElement(tag);
    if (text !== undefined) item.textContent = text;
    if (className) item.className = className;
    return item;
}
function button(text, action) {
    const b = node("button", text); b.type = "button";
    b.addEventListener("click", () => Promise.resolve().then(action).catch(error => status(error.message)));
    return b;
}
async function api(path, method = "GET", data, additionalHeaders = {}) {
    const headers = token ? {...additionalHeaders, Authorization: "Bearer " + token} : {...additionalHeaders};
    const body = data instanceof FormData ? data : data === undefined ? undefined : JSON.stringify(data);
    if (data !== undefined && !(data instanceof FormData)) headers["Content-Type"] = "application/json";
    const response = await fetch(path, {method, headers, body, cache:"no-store"});
    if (!response.ok) {
        if (response.status === 401 && token) clearSession();
        throw new Error(response.status === 429 ? "Resource or rate limit reached. Try again later." : "Request failed (" + response.status + ").");
    }
    const payload=await response.text();
    return payload ? JSON.parse(payload) : null;
}
function clearSession() {
    epoch++; token = ""; conversation = null; activeRequest = null; retryRequest = null; selected.clear(); documents = [];
    for (const id of ["docs","chats","turns","quota","sources","upload-status"]) el(id).textContent="";
    el("question").value=""; el("login-form").reset(); el("workspace").hidden=true; el("login").hidden=false;
    el("logout").hidden=true; el("ask").disabled=true; el("cancel").disabled=true;
}
el("login-form").addEventListener("submit", async event => {
    event.preventDefault(); status("");
    const form = new FormData(event.target);
    try {
        const response = await api("/api/auth/login","POST",{email:form.get("email"),password:form.get("password")});
        token=response.token; epoch++; event.target.reset(); el("login").hidden=true; el("workspace").hidden=false;
        el("logout").hidden=false; await refresh();
    } catch(error) { status(error.message); }
});
el("logout").addEventListener("click", async () => {
    try { await api("/api/auth/logout","POST"); } catch(error) { status(error.message); } finally { clearSession(); }
});
async function preview(id, page) {
    const opened = window.open("about:blank","_blank");
    if (opened) opened.opener=null;
    try {
        const link = await api(base + "/" + id + "/view");
        const url = new URL(link.url);
        if (!["http:","https:"].includes(url.protocol)) throw new Error("Invalid source link.");
        if(page) url.hash="page="+page;
        if(opened) opened.location.href=url.href; else window.location.assign(url.href);
    } catch(error) { if(opened) opened.close(); throw error; }
}
async function showValues(id) {
    const values = await api(base+"/"+id+"/values");
    const output = node("div", values.length ? "Printed table rows" : "No reliably structured rows found.","turn");
    for(const item of values) {
        const v=item.value;
        output.append(node("p", [v.reportDate,v.testName,v.observedValue,v.unit,v.referenceRange,v.laboratoryFlag,item.method].filter(Boolean).join(" · ")));
        output.append(button("Open source",()=>preview(id,item.page)));
    }
    el("turns").append(output);
}
async function refresh() {
    if(!token)return;
    const generation=epoch;
    const [files,chats,usage]=await Promise.all([api(base+"/documents?size=50"),api(base+"/conversations?size=50"),api(base+"/usage")]);
    if(generation!==epoch)return;
    lastRefresh = Date.now();
    documents=files.items;
    const docList=el("docs"); docList.replaceChildren();
    for(const doc of documents) {
        const row=node("div",undefined,"doc"),label=node("label"),check=node("input");check.type="checkbox";
        check.checked=selected.has(doc.id);check.disabled=doc.status!=="COMPLETED";
        check.addEventListener("change",()=>{if(check.checked&&selected.size>=3){check.checked=false;status("Select up to three files.");return;}
            if(check.checked)selected.add(doc.id);else selected.delete(doc.id);});
        label.append(check,node("span",doc.fileName));row.append(label);
        row.append(node("div",[doc.status,doc.extractionState,doc.pageManifest].filter(Boolean).join(" · "),"muted"));
        row.append(button("Preview",()=>preview(doc.id)));
        if(doc.status==="COMPLETED")row.append(button("Printed values",()=>showValues(doc.id)));
        if(doc.retryable)row.append(button("Retry",async()=>{await api(base+"/"+doc.id+"/retry","POST");await refresh();}));
        row.append(button("Delete",async()=>{if(!confirm("Delete this file and its related conversations?"))return;
            await api(base+"/"+doc.id,"DELETE");selected.delete(doc.id);if(conversation?.scanIds.includes(doc.id))resetChat();await refresh();}));
        docList.append(row);
    }
    const chatList=el("chats");chatList.replaceChildren();
    for(const chat of chats.items){const row=node("div",undefined,"chat");row.append(button(chat.title,()=>openChat(chat)));
        row.append(button("Delete",async()=>{if(!confirm("Delete this conversation?"))return;await api(base+"/conversations/"+chat.id,"DELETE");
            if(conversation?.id===chat.id)resetChat();await refresh();}));chatList.append(row);}
    el("quota").textContent="Daily usage (UTC): "+usage.documentUploads+"/"+usage.documentLimit+" documents · "
        +usage.imageUploads+"/"+usage.imageLimit+" images · "+usage.ocrJobs+"/"+usage.ocrLimit+" OCR jobs · "
        +usage.textRequests+"/"+usage.textLimit+" text · "+usage.visionRequests+"/"+usage.visionLimit+" vision · "
        +(usage.storageBytes/1048576).toFixed(1)+"/"+(usage.storageLimitBytes/1048576).toFixed(0)+" MiB · "
        +usage.reservedUnits+"/"+usage.reservedUnitLimit+" reserved units"
        +(usage.usageReports ? " · "+usage.reportedTokens+" provider-reported tokens" : "");
}
async function upload(files) {
    if(!token)return;const generation=epoch;let count=0;
    for(const file of files){if(generation!==epoch)return;el("upload-status").textContent="Uploading "+file.name;
        try {const form=new FormData();form.append("file",file);await api(base+"/upload","POST",form);count++;}
        catch (error){status(file.name+": "+error.message);}}
    if(generation!==epoch)return;el("upload-status").textContent=count+" file(s) accepted. Processing in background."; await refresh();
}
el("files").addEventListener("change",event=>{upload([...event.target.files]).catch(e=>status(e.message));event.target.value="";});
el("drop").addEventListener("dragover",event=>{event.preventDefault();el("drop").classList.add("drag");});
el("drop").addEventListener("dragleave",()=>el("drop").classList.remove("drag"));
el("drop").addEventListener("drop",event=>{event.preventDefault();el("drop").classList.remove("drag");upload([...event.dataTransfer.files]).catch(e=>status(e.message));});
function resetChat(){conversation=null;retryRequest=null;el("chat-title").textContent="Review your documents";el("sources").textContent="";el("turns").replaceChildren();el("ask").disabled=true;}
async function openChat(chat){
    if(activeRequest)throw new Error("Wait for the current request to complete or cancel it.");
    const generation=epoch;const turns=await api(base+"/conversations/"+chat.id+"/turns?size=50");
    if(generation!==epoch)return;if(conversation?.id!==chat.id)retryRequest=null;conversation=chat;el("chat-title").textContent=chat.title;
    el("sources").textContent=chat.scanIds.map(id=>documents.find(d=>d.id===id)?.fileName??"Document "+id).join(" · ");
    el("turns").replaceChildren();turns.items.forEach(renderTurn);el("ask").disabled=false;
}
el("new-chat").addEventListener("click",async()=>{try{if(activeRequest)throw new Error("A request is active.");if(!selected.size)throw new Error("Select completed files.");
    const chat=await api(base+"/conversations","POST",{title:"Document review "+new Date().toLocaleDateString(),scanIds:[...selected]});
    await openChat(chat);await refresh();}catch(error){status(error.message);}});
function renderTurn(turn){
    if ([...el("turns").children].some(row=>row.dataset.turnId===String(turn.id))) return;
    const row=node("article",undefined,"turn");row.dataset.turnId=String(turn.id);row.append(node("strong",turn.question),node("p",turn.answer),node("small",turn.outcome,"muted"));
    for(const cite of turn.citations){const ref=node("div",undefined,"citation");
        ref.append(node("strong",[cite.kind??"NATIVE_TEXT",cite.fileName,cite.pageNumber?"Page "+cite.pageNumber:"",cite.model].filter(Boolean).join(" · ")),
            node("p",cite.excerpt));if(cite.ocrConfidence!=null)ref.append(node("small","OCR engine confidence: "+Math.round(cite.ocrConfidence)+"%"));
        ref.append(button("Open original",()=>preview(cite.scanId,cite.pageNumber)));row.append(ref);}
    el("turns").append(row);el("turns").scrollTop=el("turns").scrollHeight;
}
el("question-form").addEventListener("submit",async event=>{event.preventDefault();if(!conversation||activeRequest)return;
    const question=el("question").value, mode=el("mode").value;
    if (!retryRequest || retryRequest.id!==conversation.id || retryRequest.question!==question || retryRequest.mode!==mode) {
        const key=Array.from(crypto.getRandomValues(new Uint8Array(16)),b=>b.toString(16).padStart(2,"0")).join("");
        retryRequest={id:conversation.id,question,mode,key};
    }
    const request={...retryRequest,generation:epoch,cancelled:false};activeRequest=request;el("ask").disabled=true;el("cancel").disabled=false;status("Retrieving evidence…");
    try{const turn=await api(base+"/conversations/"+request.id+"/turns","POST",{question,mode},{"Idempotency-Key":request.key});
        if(epoch===request.generation&&!request.cancelled){retryRequest=null;renderTurn(turn);el("question").value="";status("");}}
    catch(error){if(epoch===request.generation&&!request.cancelled)status(error.message);}
    finally{if(activeRequest===request){activeRequest=null;el("ask").disabled=!conversation;el("cancel").disabled=true;refresh().catch(e=>status(e.message));}}});
el("cancel").addEventListener("click",async()=>{const request=activeRequest;if(!request)return;
    try{await api(base+"/conversations/"+request.id+"/cancel","POST");request.cancelled=true;retryRequest=null;status("Cancellation requested. Waiting for the processing slot to release.");el("cancel").disabled=true;}
    catch(error){status(error.message);}});
el("question").addEventListener("input",()=>{if(!activeRequest)retryRequest=null;});
el("mode").addEventListener("change",()=>{if(!activeRequest)retryRequest=null;});
setInterval(async ()=>{
    if (!token || document.hidden || pollActive) return;
    const pending = documents.some(doc=>["UPLOADED","ANALYSING","DELETE_PENDING"].includes(doc.status));
    if (!pending && Date.now()-lastRefresh < 30000) return;
    pollActive=true;
    try { await refresh(); } catch(error) { status(error.message); }
    finally { pollActive=false; }
},5000);
