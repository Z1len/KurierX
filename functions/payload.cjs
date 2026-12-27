function payload(space,uid,id,data){
 if(space!=='live'||typeof uid!=='string'||typeof id!=='string')return null
 const title=data.type==='TRANSFER'?'Предложен другой склад':data.type==='REQUEST'?'Решение по заявке':'График изменён'
 const before=new Map((Array.isArray(data.before)?data.before:[]).map(b=>[b.date,b]))
 const after=new Map((Array.isArray(data.after)?data.after:[]).map(b=>[b.date,b]))
 const changed=[...new Set([...before.keys(),...after.keys()])].filter(d=>JSON.stringify(before.get(d))!==JSON.stringify(after.get(d))).sort()
 const body=data.type==='TRANSFER'?'Подтверди или отклони предложение в календаре KurierX':changed.length?'Изменены даты: '+changed.slice(0,4).join(', ')+(changed.length>4?' и ещё '+(changed.length-4):''):'Открой календарь KurierX'+(data.month?' · '+data.month:'')
 return {uid,id,title,body,month:String(data.month??''),type:String(data.type??'SCHEDULE')}
}
module.exports={payload}
