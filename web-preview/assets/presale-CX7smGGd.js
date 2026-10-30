import{y as r}from"./index-DE-XDNwc.js";function p(){return r.get("/presales")}function n(s,e){const t=e?`?addressId=${e}`:"";return r.post(`/presales/${s}/reserve${t}`)}export{n as a,p};
