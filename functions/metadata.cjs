function personFields(user,key){
 if(!user)return {status:'DELETED'}
 return {firstName:user.firstName,lastName:user.lastName,courierId:user.courierId,
  status:key?.status==='USED'&&key.userId===user.uid?user.status:'REVOKED',
  threeRings:key?.threeRings===true,coordinator:key?.coordinator===true}
}
module.exports={personFields}
