function weightedRows(sorted,N,span,w,tol){const left=[...sorted],rows=[];let row=[],used=0;
 while(left.length){const top=left[0];let j=used+span(top)<=N?0:left.findIndex(x=>used+span(x)<=N&&w(top)-w(x)<=tol);
  if(j<0&&row.length){rows.push(row);row=[];used=0;continue}if(j<0)j=0;const x=left.splice(j,1)[0];row.push(x);used+=span(x)}
 if(row.length)rows.push(row);return rows}
