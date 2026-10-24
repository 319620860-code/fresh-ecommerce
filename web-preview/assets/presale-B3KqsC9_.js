import{r}from"./index-CUK-2D74.js";function p(){return r.get("/presales")}function n(s,e){const t=e?`?addressId=${e}`:"";return r.post(`/presales/${s}/reserve${t}`)}export{n as a,p};
