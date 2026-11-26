// Browser-side checks. Alpha colors are composited before measuring contrast.
module.exports = function auditRenderedCommerce(selector = '.commerce-app *') {
  const rgb = value => (value.match(/[\d.]+/g) || []).map(Number);
  const blend = (fg,bg) => fg.slice(0,3).map((c,i)=>c*(fg[3]??1)+bg[i]*(1-(fg[3]??1)));
  const background = element => {
    const layers=[];
    for(let e=element;e;e=e.parentElement) layers.unshift(rgb(getComputedStyle(e).backgroundColor));
    return layers.reduce((bg,fg)=>fg.length>=3?blend(fg,bg):bg,[255,255,255]);
  };
  const luminance = color => color.map(v=>{v/=255;return v<=.04045?v/12.92:((v+.055)/1.055)**2.4;}).reduce((sum,v,i)=>sum+v*[.2126,.7152,.0722][i],0);
  const findings=[];
  for(const e of document.querySelectorAll(selector)) {
    const r=e.getBoundingClientRect(),s=getComputedStyle(e);
    if(!r.width || !r.height || s.visibility==='hidden' || e.closest('[aria-hidden="true"], [hidden]') || e.matches(':disabled') || !Array.from(e.childNodes).some(n=>n.nodeType===3 && n.textContent.trim())) continue;
    const fg=rgb(s.color); if(fg.length<3)continue;
    const bg=background(e),l1=luminance(blend(fg,bg)),l2=luminance(bg);
    const ratio=(Math.max(l1,l2)+.05)/(Math.min(l1,l2)+.05);
    const size=parseFloat(s.fontSize), large=size>=24 || (size>=18.66 && parseFloat(s.fontWeight)>=700);
    if(ratio<(large?3:4.5)) findings.push({rule:'contrast',text:e.textContent.trim().slice(0,80),ratio:Math.round(ratio*100)/100});
    if(size<12) findings.push({rule:'small-text',text:e.textContent.trim().slice(0,80),size});
  }
  return findings;
};
