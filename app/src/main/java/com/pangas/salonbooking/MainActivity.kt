package com.pangas.salonbooking

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import android.os.IBinder
import android.app.Service
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import java.text.SimpleDateFormat
import java.util.*
import org.json.JSONArray
import org.json.JSONObject
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.media.RingtoneManager
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.*
import java.util.concurrent.TimeUnit
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.widget.Toast
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.flow.first

val Gold = Color(0xFFFFC107); val Dark = Color(0xFF0F0F14); val CardDark = Color(0xFF1C1C24)

// ---------- ROOM ----------
@Entity(tableName="services") data class ServiceEntity(@PrimaryKey(autoGenerate=true) val id:Int=0, val name:String, val price:Int, val minutes:Int)
@Entity(tableName="staff") data class StaffEntity(@PrimaryKey(autoGenerate=true) val id:Int=0, val name:String, val commission:Int)
@Entity(tableName="bookings") data class BookingEntity(
    @PrimaryKey(autoGenerate=true) val id:Int=0, val client:String, val phone:String,
    val serviceName:String, val price:Int, val staffName:String, val commission:Int,
    val date:String, val time:String, val paid:Boolean=false, val done:Boolean=false, val paymentMethod:String="Cash", val commissionPaid:Boolean=false
)
@Entity(tableName="expenses") data class ExpenseEntity(@PrimaryKey(autoGenerate=true) val id:Int=0, val title:String, val amount:Int, val date:String)
@Dao interface SalonDao {
    @Query("SELECT * FROM services ORDER BY id") fun services(): Flow<List<ServiceEntity>>
    @Query("SELECT * FROM staff ORDER BY id") fun staff(): Flow<List<StaffEntity>>
    @Query("SELECT * FROM bookings ORDER BY date,time") fun bookings(): Flow<List<BookingEntity>>
    @Insert suspend fun insertService(s:ServiceEntity); @Insert suspend fun insertStaff(s:StaffEntity); @Insert suspend fun insertBooking(b:BookingEntity)
    @Update suspend fun updateBooking(b:BookingEntity); @Delete suspend fun deleteBooking(b:BookingEntity); @Delete suspend fun deleteService(s:ServiceEntity); @Delete suspend fun deleteStaff(s:StaffEntity)
    @Query("SELECT COUNT(*) FROM services") suspend fun serviceCount():Int
    @Query("SELECT * FROM expenses ORDER BY date DESC,id DESC") fun expenses(): Flow<List<ExpenseEntity>>
    @Insert suspend fun insertExpense(e:ExpenseEntity); @Delete suspend fun deleteExpense(e:ExpenseEntity)
}
@Database(entities=[ServiceEntity::class,StaffEntity::class,BookingEntity::class,ExpenseEntity::class], version=2, exportSchema=false)
abstract class SalonDb : RoomDatabase(){ abstract fun dao():SalonDao
    companion object{ @Volatile var INSTANCE:SalonDb?=null
        fun get(ctx:Context)=INSTANCE?:synchronized(this){ Room.databaseBuilder(ctx.applicationContext,SalonDb::class.java,"pangas_salon.db").addMigrations(object:Migration(1,2){override fun migrate(db:SupportSQLiteDatabase){db.execSQL("ALTER TABLE bookings ADD COLUMN paymentMethod TEXT NOT NULL DEFAULT 'Cash'");db.execSQL("ALTER TABLE bookings ADD COLUMN commissionPaid INTEGER NOT NULL DEFAULT 0");db.execSQL("CREATE TABLE IF NOT EXISTS expenses (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL, amount INTEGER NOT NULL, date TEXT NOT NULL)")}}).build().also{INSTANCE=it} }
    }
}


fun licenseKeyFor(salon:String):String{
    val input=(salon.trim().lowercase()+"|PANGAS_SECRET_2026")
    var h=5381L; for(c in input){ h=((h*33)+c.code) and 0xFFFFFFFFL }
    val hex=h.toString(16).uppercase().padStart(8,'0')
    return "PANGAS-"+hex.substring(0,4)+"-"+hex.substring(4,8)
}
fun isLicensed(prefs:android.content.SharedPreferences):Boolean{
    val salon=prefs.getString("salon","")?:""; val key=prefs.getString("license","")?:""
    return salon.isNotBlank() && key.equals(licenseKeyFor(salon),true)
}
fun trialDaysLeft(prefs:android.content.SharedPreferences):Int{
    var start=prefs.getLong("install_time",0L)
    if(start==0L){start=System.currentTimeMillis();prefs.edit().putLong("install_time",start).apply()}
    val used=((System.currentTimeMillis()-start)/(1000L*60*60*24)).toInt()
    return (14-used).coerceAtLeast(0)
}


class ReminderWorker(ctx:Context,params:WorkerParameters):CoroutineWorker(ctx,params){
    override suspend fun doWork():Result{
        val title=inputData.getString("title")?:"Salon Booking"; val text=inputData.getString("text")?:""
        val nm=applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if(Build.VERSION.SDK_INT>=26) nm.createNotificationChannel(NotificationChannel("bookings","Bookings",NotificationManager.IMPORTANCE_HIGH))
        val notif=NotificationCompat.Builder(applicationContext,"bookings")
            .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true).build()
        try{ NotificationManagerCompat.from(applicationContext).notify((System.currentTimeMillis()%100000).toInt(),notif) }catch(e:SecurityException){}
        return Result.success()
    }
}
fun waNumber(phone:String):String{var d=phone.filter{it.isDigit()};if(d.startsWith("27")&&d.length>=11)return d;if(d.startsWith("0"))d="27"+d.drop(1);return d}
fun reminderName(b:BookingEntity)="reminder_"+b.client.lowercase().filter{it.isLetterOrDigit()}+"_"+b.date+"_"+b.time.replace(":","")+"_"+b.serviceName.lowercase().filter{it.isLetterOrDigit()}
fun cancelReminder(ctx:Context,b:BookingEntity){try{WorkManager.getInstance(ctx).cancelUniqueWork(reminderName(b))}catch(e:Exception){}}
fun scheduleReminder(ctx:Context,b:BookingEntity){
    try{
        val fmt=SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.getDefault())
        val whenMs=fmt.parse("${b.date} ${b.time}")?.time?:return
        val delayMin=((whenMs-30*60*1000)-System.currentTimeMillis())/60000
        if(delayMin<=0) return
        val req=OneTimeWorkRequestBuilder<ReminderWorker>()
            .setInitialDelay(delayMin,TimeUnit.MINUTES)
            .setInputData(workDataOf("title" to "Booking in 30 min: ${b.client}","text" to "${b.serviceName} with ${b.staffName} at ${b.time} • R${b.price} • ${b.phone}"))
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(reminderName(b),ExistingWorkPolicy.REPLACE,req)
    }catch(e:Exception){}
}

fun showHeadsUp(ctx:Context,title:String,text:String){
    val channelId="bookings_v2"
    val nm=ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    if(Build.VERSION.SDK_INT>=26){
        val channel=NotificationChannel(channelId,"New Bookings",NotificationManager.IMPORTANCE_HIGH).apply{
            description="New online salon bookings"
            enableVibration(true)
            vibrationPattern=longArrayOf(0,300,200,300)
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),null)
            lockscreenVisibility=android.app.Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(channel)
    }
    val intent=Intent(ctx,MainActivity::class.java).apply{flags=Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP}
    val pending=PendingIntent.getActivity(ctx,System.currentTimeMillis().toInt(),intent,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val notif=NotificationCompat.Builder(ctx,channelId)
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle(title).setContentText(text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setPriority(NotificationCompat.PRIORITY_MAX)
        .setCategory(NotificationCompat.CATEGORY_MESSAGE)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .setDefaults(NotificationCompat.DEFAULT_ALL)
        .setVibrate(longArrayOf(0,300,200,300))
        .setAutoCancel(true).setContentIntent(pending).build()
    try{NotificationManagerCompat.from(ctx).notify((System.currentTimeMillis()%100000).toInt(),notif)}catch(e:SecurityException){}
}

fun shareText(ctx:Context,subject:String,text:String){
    val i=Intent(Intent.ACTION_SEND).apply{type="text/plain";putExtra(Intent.EXTRA_SUBJECT,subject);putExtra(Intent.EXTRA_TEXT,text)}
    ctx.startActivity(Intent.createChooser(i,subject))
}


fun receiptText(ctx:Context,b:BookingEntity):String{
    val salon=ctx.getSharedPreferences("pangas",Context.MODE_PRIVATE).getString("salon","My Salon")
    return "$salon\n------------------------\nRECEIPT\nClient: ${b.client}\nService: ${b.serviceName}\nStaff: ${b.staffName}\nDate: ${b.date} ${b.time}\n------------------------\nTOTAL: R${b.price}\nStatus: ${if(b.paid)"PAID" else "UNPAID"}\n------------------------\nThank you!\nPowered by PANGAS\n\n\n"
}
fun printBluetooth(ctx:Context,mac:String,text:String,onResult:(String)->Unit){
    Thread{
        try{
            val adapter=(ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
                ?: throw Exception("No Bluetooth")
            if(!adapter.isEnabled) throw Exception("Turn Bluetooth ON")
            val device=adapter.getRemoteDevice(mac)
            val socket=device.createRfcommSocketToServiceRecord(UUID.fromString("00001101-0000-1000-8000-00805F9B34FB"))
            adapter.cancelDiscovery(); socket.connect()
            val out=socket.outputStream
            out.write(byteArrayOf(0x1B,0x40)) // init
            out.write(byteArrayOf(0x1B,0x61,0x01)) // center
            out.write(text.toByteArray(Charsets.UTF_8))
            out.write(byteArrayOf(0x1D,0x56,0x00)) // cut if supported
            out.flush(); Thread.sleep(500); socket.close()
            (ctx as? ComponentActivity)?.runOnUiThread{onResult("Printed ✓")}
        }catch(e:Exception){
            (ctx as? ComponentActivity)?.runOnUiThread{onResult("Print failed: ${e.message}")}
        }
    }.start()
}
fun pairedPrinters(ctx:Context):List<Pair<String,String>>{
    return try{
        val adapter=(ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        adapter?.bondedDevices?.map{ (it.name?:"Printer") to it.address } ?: emptyList()
    }catch(e:SecurityException){ emptyList() }
}


fun timeToMin(t:String):Int{val a=t.trim().split(":");return if(a.size==2)(a[0].toIntOrNull()?:0)*60+(a[1].toIntOrNull()?:0) else 0}
fun clashBooking(bookings:List<BookingEntity>,services:List<ServiceEntity>,staffName:String,date:String,time:String,serviceName:String):BookingEntity?{
 val start=timeToMin(time);val dur=services.firstOrNull{it.name==serviceName}?.minutes?:60;val end=start+dur
 return bookings.firstOrNull{b->b.staffName==staffName&&b.date==date&&!b.done&&run{val bs=timeToMin(b.time);val bd=services.firstOrNull{it.name==b.serviceName}?.minutes?:60;start<bs+bd&&bs<end}}
}


fun deleteCloudBooking(ctx:Context,b:BookingEntity){
 val code=ctx.getSharedPreferences("pangas",Context.MODE_PRIVATE).getString("salon_code","")?:""
 if(code.isBlank())return
 FirebaseFirestore.getInstance().collection("salons").document(code).collection("bookings")
 .whereEqualTo("date",b.date).whereEqualTo("time",b.time).whereEqualTo("client",b.client)
 .get().addOnSuccessListener{it.documents.forEach{d->d.reference.delete()}}}
class BookingService:Service(){
 override fun onBind(i:Intent?):IBinder?=null
 override fun onStartCommand(i:Intent?,f:Int,id:Int):Int{
  val nm=getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
  if(Build.VERSION.SDK_INT>=26) nm.createNotificationChannel(NotificationChannel("salon_service","Salon Service",NotificationManager.IMPORTANCE_LOW))
  val pi=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
  val n=NotificationCompat.Builder(this,"salon_service").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("MY SALON").setContentText("Listening for bookings").setContentIntent(pi).setOngoing(true).build()
  try{startForeground(9001,n)}catch(e:Exception){}
  run{val c=(getSharedPreferences("pangas",Context.MODE_PRIVATE).getString("salon_code","")?:"").trim().uppercase();if(c!=currentCode)listening=false};if(!listening){listening=true;listen()}
  return START_STICKY
 }
 fun listen(){
  val prefs=getSharedPreferences("pangas",Context.MODE_PRIVATE)
  val code=(prefs.getString("salon_code","")?:"").trim().uppercase()
  if(code.isBlank()){listening=false;return}
  val dao=SalonDb.get(this).dao()
  reg?.remove();currentCode=code;reg=FirebaseFirestore.getInstance().collection("salons").document(code).collection("bookings").addSnapshotListener{snap,_->
   snap?.documentChanges?.filter{it.type==com.google.firebase.firestore.DocumentChange.Type.REMOVED}?.forEach{ch->val d=ch.document;kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch{val hit=dao.bookings().first().filter{it.client==(d.getString("client")?:"")&&it.date==(d.getString("date")?:"")&&it.time==(d.getString("time")?:"")};hit.forEach{cancelReminder(this@BookingService,it);dao.deleteBooking(it)};if(hit.isNotEmpty())showHeadsUp(this@BookingService,"❌ Booking cancelled",(d.getString("client")?:"")+" "+(d.getString("date")?:"")+" "+(d.getString("time")?:""))}}
   snap?.documents?.forEach{doc->
    if(doc.getBoolean("imported")!=true){
     val seen=prefs.getStringSet("imported_ids",emptySet())?:emptySet()
     if(doc.id !in seen){
      prefs.edit().putStringSet("imported_ids",seen+doc.id).apply()
      CoroutineScope(Dispatchers.IO).launch{
       val staffName=doc.getString("staffName")?:"Any staff"
       val comm=dao.staff().first().firstOrNull{it.name==staffName}?.commission?:0
       val b=BookingEntity(client=doc.getString("client")?:"Client",phone=doc.getString("phone")?:"",serviceName=doc.getString("serviceName")?:"Service",price=(doc.getLong("price")?:0).toInt(),staffName=staffName,commission=comm,date=doc.getString("date")?:"",time=doc.getString("time")?:"")
       val clash=clashBooking(dao.bookings().first(),dao.services().first(),b.staffName,b.date,b.time,b.serviceName)
       if(clash!=null){
        doc.reference.update("imported",true)
        showHeadsUp(this@BookingService,"⚠️ Double booking blocked","${b.staffName} already has ${clash.client} ${clash.date} ${clash.time}. New: ${b.client} ${b.time}")
       }else{
        dao.insertBooking(b);scheduleReminder(this@BookingService,b)
        doc.reference.update("imported",true)
        showHeadsUp(this@BookingService,"New online booking: ${b.client}","${b.serviceName} - ${b.date} ${b.time} - R${b.price} - ${b.phone}")
       }
      }
     }
    }
   }
  }
 }
 companion object{var listening=false;var currentCode="";var reg:com.google.firebase.firestore.ListenerRegistration?=null}
}

class MainActivity:ComponentActivity(){ override fun onCreate(s:Bundle?){ super.onCreate(s)
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
            ActivityCompat.requestPermissions(this,arrayOf(android.Manifest.permission.POST_NOTIFICATIONS,android.Manifest.permission.BLUETOOTH_CONNECT),1)
        try{ if(android.os.Build.VERSION.SDK_INT>=26) startForegroundService(android.content.Intent(this,BookingService::class.java)) else startService(android.content.Intent(this,BookingService::class.java)) }catch(e:Exception){}
 setContent{ SalonApp() } } }

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun SalonApp(){
    val ctx=LocalContext.current; val dao=remember{SalonDb.get(ctx).dao()}
    val scope=rememberCoroutineScope()
    val prefs=remember{ctx.getSharedPreferences("pangas",Context.MODE_PRIVATE)}
    var unlocked by remember{mutableStateOf(false)}
    var tab by remember{mutableIntStateOf(0)}; var showAdd by remember{mutableStateOf(false)}; var editBooking by remember{mutableStateOf<BookingEntity?>(null)}
    val today=SimpleDateFormat("yyyy-MM-dd",Locale.getDefault()).format(Date())

    LaunchedEffect(Unit){ if(dao.serviceCount()==0){
        listOf(ServiceEntity(name="Haircut",price=80,minutes=30),ServiceEntity(name="Fade + Beard",price=120,minutes=45),ServiceEntity(name="Braids",price=350,minutes=180),ServiceEntity(name="Wig Install",price=250,minutes=60),ServiceEntity(name="Nails - Gel",price=180,minutes=60),ServiceEntity(name="Relaxer",price=200,minutes=90)).forEach{dao.insertService(it)}
        listOf(StaffEntity(name="Thabo",commission=40),StaffEntity(name="Naledi",commission=45),StaffEntity(name="Sipho",commission=40)).forEach{dao.insertStaff(it)}
    }}
    val services by dao.services().collectAsStateWithLifecycle(emptyList())
    val staff by dao.staff().collectAsStateWithLifecycle(emptyList())
    val bookings by dao.bookings().collectAsStateWithLifecycle(emptyList())
    LaunchedEffect(services,staff){
        val code=prefs.getString("salon_code","")?:""
        if(code.length>=4 && services.isNotEmpty() && staff.isNotEmpty()){
            val data=hashMapOf<String,Any>("name" to (prefs.getString("salon","My Salon")?:"My Salon"),"services" to services.map{hashMapOf("name" to it.name,"price" to it.price,"minutes" to it.minutes)},"staff" to staff.map{it.name})
            try{com.google.firebase.firestore.FirebaseFirestore.getInstance().collection("salons").document(code).set(data)}catch(e:Exception){}
        }
    }
    LaunchedEffect(Unit){
        val code=(prefs.getString("salon_code","")?:"").trim().uppercase()
        if(false){ // moved to BookingService
            FirebaseFirestore.getInstance().collection("salons").document(code).collection("bookings")
            .addSnapshotListener{snap,_->
                snap?.documents?.forEach{doc->
                    if(doc.getBoolean("imported")!=true){
                        val seen=prefs.getStringSet("imported_ids",emptySet())?:emptySet()
                        if(doc.id !in seen){
                            prefs.edit().putStringSet("imported_ids",seen+doc.id).apply()
                            scope.launch{
                                val staffName=doc.getString("staffName")?:"Any staff"
                                val comm=dao.staff().first().firstOrNull{it.name==staffName}?.commission?:0
                                val b=BookingEntity(client=doc.getString("client")?:"Client",phone=doc.getString("phone")?:"",serviceName=doc.getString("serviceName")?:"Service",price=(doc.getLong("price")?:0).toInt(),staffName=staffName,commission=comm,date=doc.getString("date")?:"",time=doc.getString("time")?:"")
                                dao.insertBooking(b); scheduleReminder(ctx,b)
                                doc.reference.update("imported",true)
                                showHeadsUp(ctx,"New online booking: ${b.client}","${b.serviceName} - ${b.date} ${b.time} - R${b.price} - ${b.phone}")
                            }
                        }
                    }
                }
            }
        }
    }

    MaterialTheme(colorScheme=darkColorScheme(primary=Gold,background=Dark,surface=CardDark)){
        if(!unlocked){ PinScreen(prefs){unlocked=true}; return@MaterialTheme }
        if(!isLicensed(prefs) && trialDaysLeft(prefs)<=0){ LicenseScreen(prefs); return@MaterialTheme }
        Scaffold(containerColor=Dark,
            topBar={TopAppBar(title={Column{Text((prefs.getString("salon","")?:"").ifBlank{"My Salon"}.uppercase(),color=Gold,fontWeight=FontWeight.Black,fontSize=22.sp,maxLines=1);Text("Salon Manager by PANGAS • "+if(isLicensed(prefs))"Licensed ✓" else "Trial ${trialDaysLeft(prefs)}d left",color=Color.Gray,fontSize=12.sp)}},
                actions={IconButton(onClick={unlocked=false}){Icon(Icons.Default.Lock,null,tint=Gold)}},
                colors=TopAppBarDefaults.topAppBarColors(containerColor=Dark))},
            floatingActionButton={if(tab<=1) FloatingActionButton(onClick={showAdd=true},containerColor=Gold){Icon(Icons.Default.Add,null,tint=Color.Black)}},
            bottomBar={NavigationBar(containerColor=CardDark){
                listOf("Today" to Icons.Default.Home,"Bookings" to Icons.Default.DateRange,"Services" to Icons.Default.ContentCut,"Staff" to Icons.Default.Person,"Money" to Icons.Default.AttachMoney).forEachIndexed{i,(l,icon)->
                    NavigationBarItem(selected=tab==i,onClick={tab=i},icon={Icon(icon,null)},label={Text(l,fontSize=10.sp)})}
            }}
        ){pad-> Box(Modifier.padding(pad).fillMaxSize()){
            when(tab){
                0->Dashboard(bookings.filter{it.date==today},dao,scope){editBooking=it}
                1->BookingList(bookings,dao,scope){editBooking=it}
                2->ServiceList(services,onDelete={scope.launch{dao.deleteService(it)}}){scope.launch{dao.insertService(it)}}
                3->StaffList(staff,bookings,onDelete={scope.launch{dao.deleteStaff(it)}}){scope.launch{dao.insertStaff(it)}}
                4->Money(bookings,prefs,dao,scope,services,staff)
            }}}
        if(showAdd && services.isNotEmpty() && staff.isNotEmpty())
            AddBooking(services,staff,today,{showAdd=false}){val clash=clashBooking(bookings,services,it.staffName,it.date,it.time,it.serviceName);if(clash!=null){android.widget.Toast.makeText(ctx,"Double booking blocked: ${it.staffName} already has ${clash.client} ${clash.date} ${clash.time}",android.widget.Toast.LENGTH_LONG).show()}else{scope.launch{dao.insertBooking(it)};addCloudBooking(ctx,it,services.firstOrNull{x->x.name==it.serviceName}?.minutes?:60);scheduleReminder(ctx,it);showAdd=false}}
        if(editBooking!=null && services.isNotEmpty() && staff.isNotEmpty())
            AddBooking(services,staff,today,{editBooking=null},existing=editBooking){nb->val clash=clashBooking(bookings.filter{it.id!=nb.id},services,nb.staffName,nb.date,nb.time,nb.serviceName);if(clash!=null){android.widget.Toast.makeText(ctx,"Double booking blocked: ${nb.staffName} already has ${clash.client} ${clash.date} ${clash.time}",android.widget.Toast.LENGTH_LONG).show()}else{val ob=editBooking;if(ob!=null&&(ob.date!=nb.date||ob.time!=nb.time||ob.staffName!=nb.staffName)){deleteCloudBooking(ctx,ob);addCloudBooking(ctx,nb,services.firstOrNull{x->x.name==nb.serviceName}?.minutes?:60)};scope.launch{dao.updateBooking(nb)};scheduleReminder(ctx,nb);editBooking=null}}
    }
}

@Composable fun PinScreen(prefs:android.content.SharedPreferences,onUnlock:()->Unit){
    val saved=prefs.getString("pin",null); var pin by remember{mutableStateOf("")}; var err by remember{mutableStateOf("")}
    Column(Modifier.fillMaxSize().background(Dark).padding(24.dp),verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally){
        Text("✂️",fontSize=54.sp); Text("PANGAS",color=Gold,fontWeight=FontWeight.Black,fontSize=32.sp); Text("Salon Booking",color=Color.White)
        Spacer(Modifier.height(24.dp))
        Text(if(saved==null)"Create 4-digit PIN" else "Enter PIN",color=Color.Gray)
        OutlinedTextField(pin,{if(it.length<=4)pin=it},visualTransformation=PasswordVisualTransformation(),label={Text("PIN")},modifier=Modifier.fillMaxWidth())
        if(err.isNotEmpty()) Text(err,color=Color.Red)
        Spacer(Modifier.height(16.dp))
        Button(onClick={ if(pin.length<4)err="PIN must be 4 digits" else if(saved==null){prefs.edit().putString("pin",pin).apply();onUnlock()} else if(pin==saved)onUnlock() else err="Wrong PIN" },
            Modifier.fillMaxWidth().height(54.dp),colors=ButtonDefaults.buttonColors(containerColor=Gold)){Text(if(saved==null)"Set PIN & Open" else "Unlock",color=Color.Black,fontWeight=FontWeight.Bold)}
        Text("Forgot PIN? Clear app data in Settings to reset.",color=Color.DarkGray,fontSize=12.sp,modifier=Modifier.padding(top=16.dp))
    }
}

@Composable fun Stat(t:String,v:String,m:Modifier=Modifier){Card(m,colors=CardDefaults.cardColors(containerColor=CardDark),shape=RoundedCornerShape(16.dp)){Column(Modifier.padding(16.dp)){Text(t,color=Color.Gray,fontSize=12.sp);Text(v,color=Gold,fontWeight=FontWeight.Bold,fontSize=20.sp)}}}

@Composable fun Dashboard(today:List<BookingEntity>,dao:SalonDao,scope:CoroutineScope,onEdit:(BookingEntity)->Unit={}){
    LazyColumn(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        item{Row(horizontalArrangement=Arrangement.spacedBy(12.dp)){Stat("Today","${today.size}",Modifier.weight(1f));Stat("Expected","R${today.sumOf{it.price}}",Modifier.weight(1f));Stat("Paid","R${today.filter{it.paid}.sumOf{it.price}}",Modifier.weight(1f))}}
        item{Text("Today's Appointments",fontWeight=FontWeight.Bold,fontSize=18.sp,color=Color.White)}
        items(today,key={it.id}){BookingCard(it,dao,scope,onEdit)}
        if(today.isEmpty())item{Text("No bookings today. Tap + to add.",color=Color.Gray)}
    }
}
@Composable fun BookingCard(b:BookingEntity,dao:SalonDao,scope:CoroutineScope,onEdit:(BookingEntity)->Unit={}){
    val ctx=LocalContext.current
    var showPrinters by remember{mutableStateOf(false)}
    var showHistory by remember{mutableStateOf(false)}
    val allBookings by dao.bookings().collectAsStateWithLifecycle(emptyList())
    Card(colors=CardDefaults.cardColors(containerColor=CardDark),shape=RoundedCornerShape(16.dp)){Column(Modifier.padding(16.dp)){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Column{Text(b.client+"  ›",fontWeight=FontWeight.Bold,color=Gold,fontSize=17.sp,modifier=Modifier.clickable{showHistory=true});Text("${b.serviceName} • ${b.staffName}\n${b.date}",color=Color.Gray)}
            Column(horizontalAlignment=Alignment.End){Text(b.time,color=Gold,fontWeight=FontWeight.Bold);Text("R${b.price}",color=Color.White)}
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp),modifier=Modifier.horizontalScroll(rememberScrollState())){
            FilterChip(b.paid,{scope.launch{dao.updateBooking(b.copy(paid=!b.paid))}},label={Text(if(b.paid)"Paid ✓" else "Mark Paid")})
            if(b.paid){listOf("Cash","Card","EFT").forEach{m->FilterChip(b.paymentMethod==m,{scope.launch{dao.updateBooking(b.copy(paymentMethod=m))}},label={Text(m)})}
            FilterChip(b.commissionPaid,{scope.launch{dao.updateBooking(b.copy(commissionPaid=!b.commissionPaid))}},label={Text(if(b.commissionPaid)"Commission Paid ✓" else "Commission Paid?")})}
            FilterChip(b.done,{scope.launch{dao.updateBooking(b.copy(done=!b.done))}},label={Text(if(b.done)"Done ✓" else "Done")})
            OutlinedButton(onClick={val msg="Hi ${b.client}, reminder: ${b.serviceName} on ${b.date} at ${b.time}. See you soon!";ctx.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://wa.me/${waNumber(b.phone)}?text=${Uri.encode(msg)}")))}){Text("WhatsApp")}
            OutlinedButton(onClick={
                val salon=ctx.getSharedPreferences("pangas",Context.MODE_PRIVATE).getString("salon","My Salon")
                val receipt="""✂️ $salon
------------------------
RECEIPT
Client: ${b.client}
Service: ${b.serviceName}
Staff: ${b.staffName}
Date: ${b.date} ${b.time}
------------------------
TOTAL: R${b.price}
Status: ${if(b.paid)"PAID ✓" else "UNPAID"}
------------------------
Thank you! Powered by PANGAS"""
                shareText(ctx,"Receipt ${b.client}",receipt)
            }){Text("Receipt")}
            OutlinedButton(onClick={
                val prefs=ctx.getSharedPreferences("pangas",Context.MODE_PRIVATE)
                val mac=prefs.getString("printer_mac",null)
                if(mac.isNullOrBlank()) showPrinters=true
                else printBluetooth(ctx,mac,receiptText(ctx,b)){Toast.makeText(ctx,it,Toast.LENGTH_LONG).show()}
            }){Text("🖨 Print")}
            TextButton(onClick={onEdit(b)}){Text("✏️ Edit")}
                    IconButton(onClick={cancelReminder(ctx,b);deleteCloudBooking(ctx,b);scope.launch{dao.deleteBooking(b)}}){Icon(Icons.Default.Delete,null,tint=Color.Red)}
        }
    }}

    if(showHistory){
        val mine=allBookings.filter{val bp=it.phone.filter{c->c.isDigit()};val mp=b.phone.filter{c->c.isDigit()};if(mp.isNotBlank())bp.endsWith(mp.takeLast(9)) else it.client.equals(b.client,true)}.sortedWith(compareByDescending<BookingEntity>{it.date}.thenByDescending{it.time})
        AlertDialog(onDismissRequest={showHistory=false},
            confirmButton={TextButton(onClick={showHistory=false}){Text("Close")}},
            title={Text(b.client)},
            text={Column(Modifier.verticalScroll(rememberScrollState())){
                Text("Phone: "+b.phone)
                Text("Visits: "+mine.size+"  •  Total spent: R"+mine.filter{it.paid}.sumOf{it.price})
                Text("Last service: "+(mine.firstOrNull()?.serviceName?:"-"))
                Spacer(Modifier.height(10.dp))
                mine.forEach{Text(it.date+" "+it.time+"  "+it.serviceName+"  R"+it.price+"  "+if(it.paid)"PAID" else "UNPAID")}
            }})
    }
    if(showPrinters){
        val printers=pairedPrinters(ctx)
        AlertDialog(onDismissRequest={showPrinters=false},
            confirmButton={TextButton(onClick={showPrinters=false}){Text("Close")}},
            title={Text("Choose Printer")},
            text={Column{
                if(printers.isEmpty()) Text("No paired printer found.\n\n1. Turn printer ON\n2. Phone Settings > Bluetooth > Pair printer (PIN usually 0000 or 1234)\n3. Come back and tap Print again")
                printers.forEach{(name,mac)->
                    OutlinedButton(onClick={
                        ctx.getSharedPreferences("pangas",Context.MODE_PRIVATE).edit().putString("printer_mac",mac).putString("printer_name",name).apply()
                        showPrinters=false
                        printBluetooth(ctx,mac,receiptText(ctx,b)){Toast.makeText(ctx,it,Toast.LENGTH_LONG).show()}
                    },Modifier.fillMaxWidth()){Text("$name\n$mac")}
                    Spacer(Modifier.height(8.dp))
                }
            }})
    }
}
@Composable fun BookingList(bookings:List<BookingEntity>,dao:SalonDao,scope:CoroutineScope,onEdit:(BookingEntity)->Unit={}){
    var q by remember{mutableStateOf("")}; var selected by remember{mutableStateOf("")}
    val fmt=SimpleDateFormat("yyyy-MM-dd",Locale.getDefault()); val dayFmt=SimpleDateFormat("EEE\ndd MMM",Locale.getDefault())
    val days=(0..13).map{ val c=Calendar.getInstance(); c.add(Calendar.DAY_OF_YEAR,it); fmt.format(c.time) to dayFmt.format(c.time) }
    LazyColumn(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        item{Text("Calendar & Bookings",fontWeight=FontWeight.Bold,fontSize=20.sp,color=Color.White)}
        item{Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            FilterChip(selected=="",{selected=""},label={Text("All")})
            days.forEach{(date,label)-> FilterChip(selected==date,{selected=if(selected==date)"" else date},label={Text(label)}) }
        }}
        if(selected.isNotEmpty()) item{Text("$selected • ${bookings.count{it.date==selected}} bookings • R${bookings.filter{it.date==selected}.sumOf{it.price}} expected",color=Gold)}
        item{OutlinedTextField(q,{q=it},label={Text("Search client / phone")},modifier=Modifier.fillMaxWidth())}
        items(bookings.filter{(selected.isEmpty()||it.date==selected)&&(it.client.contains(q,true)||it.phone.contains(q))},key={it.id}){BookingCard(it,dao,scope,onEdit)}
    }
}
@Composable fun ServiceList(services:List<ServiceEntity>,onDelete:(ServiceEntity)->Unit,onAdd:(ServiceEntity)->Unit){
    var toDelete by remember{mutableStateOf<ServiceEntity?>(null)}
    var name by remember{mutableStateOf("")};var price by remember{mutableStateOf("")};var mins by remember{mutableStateOf("30")}
    LazyColumn(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
        item{Text("Services & Prices",fontWeight=FontWeight.Bold,fontSize=20.sp,color=Color.White)}
        items(services,key={it.id}){s->Card(colors=CardDefaults.cardColors(containerColor=CardDark)){Row(Modifier.padding(16.dp).fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Column{Text(s.name,color=Color.White,fontWeight=FontWeight.Bold);Text("${s.minutes} min",color=Color.Gray)};Row(verticalAlignment=Alignment.CenterVertically){Text("R${s.price}",color=Gold,fontWeight=FontWeight.Bold);IconButton(onClick={toDelete=s}){Icon(Icons.Default.Delete,null,tint=Color.Red)}}}}}
        item{OutlinedTextField(name,{name=it},label={Text("New service")},modifier=Modifier.fillMaxWidth())}
        item{Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){OutlinedTextField(price,{price=it},label={Text("Price R")},modifier=Modifier.weight(1f));OutlinedTextField(mins,{mins=it},label={Text("Minutes")},modifier=Modifier.weight(1f))}}
        item{Button(onClick={if(name.isNotBlank()){onAdd(ServiceEntity(name=name,price=price.toIntOrNull()?:0,minutes=mins.toIntOrNull()?:30));name="";price=""}},Modifier.fillMaxWidth(),colors=ButtonDefaults.buttonColors(containerColor=Gold)){Text("Add Service",color=Color.Black)}}
    }
    toDelete?.let{s->AlertDialog(onDismissRequest={toDelete=null},title={Text("Delete service?")},text={Text("Remove ${s.name} (R${s.price})? Old bookings keep their price.")},confirmButton={TextButton(onClick={onDelete(s);toDelete=null}){Text("Delete",color=Color.Red)}},dismissButton={TextButton(onClick={toDelete=null}){Text("Cancel")}})}
}
@Composable fun StaffList(staff:List<StaffEntity>,bookings:List<BookingEntity>,onDelete:(StaffEntity)->Unit,onAdd:(StaffEntity)->Unit){
    var toDelete by remember{mutableStateOf<StaffEntity?>(null)}
    var name by remember{mutableStateOf("")};var comm by remember{mutableStateOf("40")}
    LazyColumn(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        item{Text("Staff & Commission",fontWeight=FontWeight.Bold,fontSize=20.sp,color=Color.White)}
        items(staff,key={it.id}){s->val earned=bookings.filter{it.staffName==s.name&&it.paid}.sumOf{it.price};val commDue=bookings.filter{it.staffName==s.name&&it.paid}.sumOf{it.price*it.commission/100}
            Card(colors=CardDefaults.cardColors(containerColor=CardDark)){Row(Modifier.padding(16.dp).fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){Column{Text(s.name,color=Color.White,fontWeight=FontWeight.Bold,fontSize=17.sp);Text("Commission: ${s.commission}%",color=Color.Gray);Text("Sales paid: R$earned • Due: R$commDue",color=Gold)};IconButton(onClick={toDelete=s}){Icon(Icons.Default.Delete,null,tint=Color.Red)}}}}
        item{OutlinedTextField(name,{name=it},label={Text("Staff name")},modifier=Modifier.fillMaxWidth())}
        item{OutlinedTextField(comm,{comm=it},label={Text("Commission %")},modifier=Modifier.fillMaxWidth())}
        item{Button(onClick={if(name.isNotBlank()){onAdd(StaffEntity(name=name,commission=comm.toIntOrNull()?:40));name=""}},Modifier.fillMaxWidth(),colors=ButtonDefaults.buttonColors(containerColor=Gold)){Text("Add Staff",color=Color.Black)}}
    }
    toDelete?.let{s->AlertDialog(onDismissRequest={toDelete=null},title={Text("Delete staff?")},text={Text("Remove ${s.name}? Old bookings and commission history stay in reports.")},confirmButton={TextButton(onClick={onDelete(s);toDelete=null}){Text("Delete",color=Color.Red)}},dismissButton={TextButton(onClick={toDelete=null}){Text("Cancel")}})}
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable fun Money(bookings:List<BookingEntity>,prefs:android.content.SharedPreferences,dao:SalonDao,scope:CoroutineScope,services:List<ServiceEntity>,staff:List<StaffEntity>){
    var period by remember{mutableStateOf("Month")}
    val fmtD=SimpleDateFormat("yyyy-MM-dd",Locale.getDefault())
    val nowD=Date(); val calD=Calendar.getInstance()
    val filtered=bookings.filter{b->
        val d=try{fmtD.parse(b.date)}catch(e:Exception){null}?:return@filter false
        when(period){
            "Today"->b.date==fmtD.format(nowD)
            "Week"->{calD.time=nowD;calD.add(Calendar.DAY_OF_YEAR,-6);!d.before(fmtD.parse(fmtD.format(calD.time)))&&!d.after(nowD)}
            "Month"->b.date.startsWith(SimpleDateFormat("yyyy-MM",Locale.getDefault()).format(nowD))
            else->true
        }
    }
    val paid=filtered.filter{it.paid}.sumOf{it.price};val owing=filtered.filter{!it.paid}.sumOf{it.price}
    val expenses by dao.expenses().collectAsStateWithLifecycle(emptyList())
    val filteredExpenses=expenses.filter{e->
        val d=try{fmtD.parse(e.date)}catch(ex:Exception){null}?:return@filter false
        when(period){
            "Today"->e.date==fmtD.format(nowD)
            "Week"->{calD.time=nowD;calD.add(Calendar.DAY_OF_YEAR,-6);!d.before(fmtD.parse(fmtD.format(calD.time)))&&!d.after(nowD)}
            "Month"->e.date.startsWith(SimpleDateFormat("yyyy-MM",Locale.getDefault()).format(nowD))
            else->true
        }
    }
    val cashTotal=filtered.filter{it.paid&&it.paymentMethod=="Cash"}.sumOf{it.price}
    val cardTotal=filtered.filter{it.paid&&it.paymentMethod=="Card"}.sumOf{it.price}
    val eftTotal=filtered.filter{it.paid&&it.paymentMethod=="EFT"}.sumOf{it.price}
    val commissionDue=filtered.filter{it.paid}.sumOf{it.price*it.commission/100}
    val commissionStillOwing=filtered.filter{it.paid&&!it.commissionPaid}.sumOf{it.price*it.commission/100}
    val expensesTotal=filteredExpenses.sumOf{it.amount}
    val profit=paid-expensesTotal-commissionDue
    var salon by remember{mutableStateOf(prefs.getString("salon","My Salon")?:"My Salon")}
    var salonCode by remember{mutableStateOf(prefs.getString("salon_code","")?:"")}
    var license by remember{mutableStateOf(prefs.getString("license","")?:"")}
    var importText by remember{mutableStateOf("")}; var msg by remember{mutableStateOf("")}
    var expTitle by remember{mutableStateOf("")}; var expAmount by remember{mutableStateOf("")}
    var curPin by remember{mutableStateOf("")}; var newPin by remember{mutableStateOf("")}
    val ctx=LocalContext.current
    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("Money Report",fontWeight=FontWeight.Bold,fontSize=20.sp,color=Color.White)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){listOf("Today","Week","Month","All").forEach{FilterChip(period==it,{period=it},label={Text(it)})}}
        Stat("Total Paid","R$paid",Modifier.fillMaxWidth());Stat("Unpaid / Owing","R$owing",Modifier.fillMaxWidth());
        Row(horizontalArrangement=Arrangement.spacedBy(12.dp)){Stat("Cash","R$cashTotal",Modifier.weight(1f));Stat("Card","R$cardTotal",Modifier.weight(1f));Stat("EFT","R$eftTotal",Modifier.weight(1f))}
        Stat("Commission Due","R$commissionDue (still owing R$commissionStillOwing)",Modifier.fillMaxWidth())
        Stat("Expenses","R$expensesTotal",Modifier.fillMaxWidth());Stat("Profit (Paid - Expenses - Commission)","R$profit",Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp));Text("Add Expense",color=Gold,fontWeight=FontWeight.Bold)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){listOf("Rent","Products","Electricity","Other").forEach{FilterChip(expTitle==it,{expTitle=it},label={Text(it)})}}
        OutlinedTextField(expTitle,{expTitle=it},label={Text("Expense name")},modifier=Modifier.fillMaxWidth())
        OutlinedTextField(expAmount,{expAmount=it.filter{c->c.isDigit()}},label={Text("Amount R")},modifier=Modifier.fillMaxWidth())
        Button(onClick={val amt=expAmount.toIntOrNull()?:0;if(expTitle.isBlank()||amt<=0){msg="Enter expense name and amount"}else{scope.launch{dao.insertExpense(ExpenseEntity(title=expTitle.trim(),amount=amt,date=fmtD.format(Date())))};expTitle="";expAmount="";msg="Expense saved"}},Modifier.fillMaxWidth(),colors=ButtonDefaults.buttonColors(containerColor=Gold)){Text("Save Expense",color=Color.Black,fontWeight=FontWeight.Bold)}
        filteredExpenses.forEach{e->Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text(e.date+"  "+e.title,color=Color.White);Row{Text("R"+e.amount,color=Gold);Spacer(Modifier.width(12.dp));Text("✕",color=Color.Red,modifier=Modifier.clickable{scope.launch{dao.deleteExpense(e)}})}}}
        Stat("Bookings ($period)","${filtered.size}",Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp));Text("Salon Settings",color=Gold,fontWeight=FontWeight.Bold)
        OutlinedTextField(salon,{salon=it},label={Text("Salon name")},modifier=Modifier.fillMaxWidth())
        Button(onClick={prefs.edit().putString("salon",salon).apply()},Modifier.fillMaxWidth(),colors=ButtonDefaults.buttonColors(containerColor=Gold)){Text("Save Salon Name",color=Color.Black)}
        Spacer(Modifier.height(8.dp));Text("Change PIN",color=Gold,fontWeight=FontWeight.Bold)
        OutlinedTextField(curPin,{if(it.length<=4)curPin=it.filter{c->c.isDigit()}},label={Text("Current PIN")},visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
        OutlinedTextField(newPin,{if(it.length<=4)newPin=it.filter{c->c.isDigit()}},label={Text("New 4-digit PIN")},visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
        OutlinedButton(onClick={
            if(curPin!=(prefs.getString("pin","")?:""))msg="Current PIN is wrong"
            else if(newPin.length<4)msg="New PIN must be 4 digits"
            else{prefs.edit().putString("pin",newPin).apply();curPin="";newPin="";msg="PIN changed ✓"}
        },Modifier.fillMaxWidth()){Text("Change PIN")}
        Spacer(Modifier.height(8.dp));Text("Online Bookings (Client App)",color=Gold,fontWeight=FontWeight.Bold)
        OutlinedTextField(salonCode,{salonCode=it.uppercase().filter{c->c.isLetterOrDigit()}},label={Text("Salon code e.g. FRESHCUTS1")},modifier=Modifier.fillMaxWidth())
        Text("Clients enter this code in Salon Booking app. Keep it unique.",color=Color.Gray,fontSize=12.sp)
        Button(onClick={
            if(salonCode.length<4){msg="Salon code too short, use 4+ letters/numbers"}
            else{
                prefs.edit().putString("salon",salon).putString("salon_code",salonCode).apply()
                val data=hashMapOf<String,Any>("name" to salon,"services" to services.map{hashMapOf("name" to it.name,"price" to it.price,"minutes" to it.minutes)},"staff" to staff.map{it.name})
                FirebaseFirestore.getInstance().collection("salons").document(salonCode).set(data)
                    .addOnSuccessListener{msg="Published online. Code: "+salonCode+". Listening for bookings.";try{if(android.os.Build.VERSION.SDK_INT>=26)ctx.startForegroundService(android.content.Intent(ctx,BookingService::class.java))else ctx.startService(android.content.Intent(ctx,BookingService::class.java))}catch(e:Exception){}}
                    .addOnFailureListener{msg="Publish failed: check internet"}
            }
        },Modifier.fillMaxWidth(),colors=ButtonDefaults.buttonColors(containerColor=Gold)){Text("Publish Salon Online",color=Color.Black,fontWeight=FontWeight.Bold)}
        Text(if(isLicensed(prefs))"License: ACTIVE ✓ for $salon" else "Trial: ${trialDaysLeft(prefs)} days left. Activate license to unlock forever.",color=if(isLicensed(prefs))Color.Green else Gold)
        OutlinedTextField(license,{license=it},label={Text("License key PANGAS-XXXX-XXXX")},modifier=Modifier.fillMaxWidth())
        Button(onClick={prefs.edit().putString("salon",salon).putString("license",license.trim().uppercase()).apply();msg=if(license.trim().equals(licenseKeyFor(salon),true))"License activated ✓ Restart app" else "Wrong key for this salon name"},Modifier.fillMaxWidth(),colors=ButtonDefaults.buttonColors(containerColor=Gold)){Text("Activate License",color=Color.Black)}
        Spacer(Modifier.height(8.dp));Text("Backup & Restore",color=Gold,fontWeight=FontWeight.Bold)
        Button(onClick={
            val root=JSONObject(); root.put("salon",salon)
            root.put("services",JSONArray().apply{services.forEach{put(JSONObject().put("name",it.name).put("price",it.price).put("minutes",it.minutes))}})
            root.put("staff",JSONArray().apply{staff.forEach{put(JSONObject().put("name",it.name).put("commission",it.commission))}})
            root.put("bookings",JSONArray().apply{bookings.forEach{put(JSONObject().put("client",it.client).put("phone",it.phone).put("serviceName",it.serviceName).put("price",it.price).put("staffName",it.staffName).put("commission",it.commission).put("date",it.date).put("time",it.time).put("paid",it.paid).put("done",it.done))}})
            val send=Intent(Intent.ACTION_SEND).apply{type="text/plain";putExtra(Intent.EXTRA_SUBJECT,"PANGAS Salon Backup $salon");putExtra(Intent.EXTRA_TEXT,root.toString())}
            ctx.startActivity(Intent.createChooser(send,"Save / Send Backup"))
        },Modifier.fillMaxWidth(),colors=ButtonDefaults.buttonColors(containerColor=Gold)){Text("Export Backup (WhatsApp / Drive)",color=Color.Black)}
        Button(onClick={
            val today=SimpleDateFormat("yyyy-MM-dd",Locale.getDefault()).format(Date())
            val list=bookings.filter{it.date==today}
            val report=buildString{
                append("✂️ $salon - Daily Report $today\n------------------------\n")
                append("Bookings: ${list.size}\nExpected: R${list.sumOf{it.price}}\nPaid: R${list.filter{it.paid}.sumOf{it.price}}\nUnpaid: R${list.filter{!it.paid}.sumOf{it.price}}\n\n")
                append("STAFF:\n"); staff.forEach{st->val e=list.filter{it.staffName==st.name&&it.paid}.sumOf{it.price};val c=list.filter{it.staffName==st.name&&it.paid}.sumOf{it.price*it.commission/100};append("${st.name}: Sales R$e • Commission R$c\n")}
                append("\nBOOKINGS:\n"); list.sortedBy{it.time}.forEach{append("${it.time} ${it.client} - ${it.serviceName} R${it.price} ${if(it.paid)"PAID" else "UNPAID"}\n")}
                append("\nPowered by PANGAS")
            }
            shareText(ctx,"Daily Report $today",report)
        },Modifier.fillMaxWidth(),colors=ButtonDefaults.buttonColors(containerColor=CardDark)){Text("Share Today's Report",color=Gold)}
        OutlinedTextField(importText,{importText=it},label={Text("Paste backup text here to restore")},modifier=Modifier.fillMaxWidth().height(110.dp))
        OutlinedButton(onClick={scope.launch{try{
            val root=JSONObject(importText); val arr=root.optJSONArray("bookings")?:JSONArray()
            var added=0;var skipped=0
            val existing=bookings.map{it.client.lowercase()+"|"+it.phone.filter{c->c.isDigit()}+"|"+it.serviceName.lowercase()+"|"+it.date+"|"+it.time}.toMutableSet()
            for(i in 0 until arr.length()){val o=arr.getJSONObject(i)
                val key=o.optString("client").lowercase()+"|"+o.optString("phone").filter{c->c.isDigit()}+"|"+o.optString("serviceName").lowercase()+"|"+o.optString("date")+"|"+o.optString("time")
                if(key in existing){skipped++}else{existing.add(key);added++;dao.insertBooking(BookingEntity(client=o.optString("client"),phone=o.optString("phone"),serviceName=o.optString("serviceName"),price=o.optInt("price"),staffName=o.optString("staffName"),commission=o.optInt("commission"),date=o.optString("date"),time=o.optString("time"),paid=o.optBoolean("paid"),done=o.optBoolean("done"),paymentMethod=o.optString("paymentMethod","Cash"),commissionPaid=o.optBoolean("commissionPaid")))}}
            msg="Restored $added bookings ✓ ($skipped duplicates skipped)"
        }catch(e:Exception){msg="Restore failed: wrong backup text"}}},Modifier.fillMaxWidth()){Text("Restore Backup")}
        if(msg.isNotEmpty())Text(msg,color=Gold)
        Text("Printer: "+(prefs.getString("printer_name",null)?:"Not set - tap Print on a booking to choose"),color=Color.Gray)
        OutlinedButton(onClick={prefs.edit().remove("printer_mac").remove("printer_name").apply();msg="Printer cleared. Tap Print to choose again."},Modifier.fillMaxWidth()){Text("Forget Printer / Change Printer")}
        Text("Data saved offline in Room. Export backup weekly.",color=Color.Gray,fontSize=12.sp)
        Spacer(Modifier.height(8.dp));Text("About",color=Gold,fontWeight=FontWeight.Bold)
        Card(colors=CardDefaults.cardColors(containerColor=CardDark)){Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Text("PANGAS",color=Gold,fontWeight=FontWeight.Black,fontSize=20.sp)
            Text("Salon Manager v6",color=Color.White,fontWeight=FontWeight.Bold)
            Text("Bookings, services, staff commission, receipts, reminders and money reports for salons & barbershops. Works offline, no internet needed.",color=Color.Gray)
            Text("Made by PANGAS - offline business apps for South African shops.",color=Color.Gray)
            Button(onClick={ctx.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://wa.me/27634574036?text=Hi%20PANGAS%2C%20I%20use%20Salon%20Booking%20and%20I%20need%20help%20%2F%20a%20license")))},Modifier.fillMaxWidth(),colors=ButtonDefaults.buttonColors(containerColor=Gold)){Text("WhatsApp PANGAS",color=Color.Black,fontWeight=FontWeight.Bold)}
        }}
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable fun AddBooking(services:List<ServiceEntity>,staff:List<StaffEntity>,today:String,onDismiss:()->Unit,existing:BookingEntity?=null,onSave:(BookingEntity)->Unit){
    var client by remember{mutableStateOf(existing?.client?:"")};var phone by remember{mutableStateOf(existing?.phone?:"")};var time by remember{mutableStateOf(existing?.time?:"10:00")};var date by remember{mutableStateOf(existing?.date?:today)}
    var service by remember{mutableStateOf(services.firstOrNull{it.name==existing?.serviceName}?:services.first())};var worker by remember{mutableStateOf(staff.firstOrNull{it.name==existing?.staffName}?:staff.first())}
    AlertDialog(onDismissRequest=onDismiss,confirmButton={Button(onClick={if(client.isNotBlank())onSave(BookingEntity(id=existing?.id?:0,client=client,phone=phone,serviceName=service.name,price=service.price,staffName=worker.name,commission=worker.commission,date=date,time=time,paid=existing?.paid?:false,done=existing?.done?:false))},colors=ButtonDefaults.buttonColors(containerColor=Gold)){Text("Save",color=Color.Black)}},
    dismissButton={TextButton(onClick=onDismiss){Text("Cancel")}},title={Text(if(existing==null)"New Booking" else "Edit Booking")},
    text={Column(verticalArrangement=Arrangement.spacedBy(10.dp),modifier=Modifier.verticalScroll(rememberScrollState())){
        OutlinedTextField(client,{client=it},label={Text("Client name")});OutlinedTextField(phone,{phone=it},label={Text("Phone 082...")})
        OutlinedTextField(date,{date=it},label={Text("Date yyyy-MM-dd")});OutlinedTextField(time,{time=it},label={Text("Time HH:mm")})
        Text("Service",color=Gold);services.forEach{FilterChip(service==it,{service=it},label={Text("${it.name} R${it.price}")})}
        Text("Staff",color=Gold);staff.forEach{FilterChip(worker==it,{worker=it},label={Text(it.name)})}
    }})
}
@Composable fun LicenseScreen(prefs:android.content.SharedPreferences){
    var salon by remember{mutableStateOf(prefs.getString("salon","")?:"")}
    var key by remember{mutableStateOf("")}; var err by remember{mutableStateOf("")}; var done by remember{mutableStateOf(false)}
    Column(Modifier.fillMaxSize().background(Dark).padding(24.dp),verticalArrangement=Arrangement.Center){
        Text("🔒",fontSize=44.sp);Text("Trial Expired",color=Gold,fontWeight=FontWeight.Black,fontSize=28.sp)
        Text("Enter salon name exactly as given to PANGAS and your license key to unlock forever.",color=Color.Gray)
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(salon,{salon=it},label={Text("Salon name")},modifier=Modifier.fillMaxWidth())
        OutlinedTextField(key,{key=it},label={Text("PANGAS-XXXX-XXXX")},modifier=Modifier.fillMaxWidth())
        if(err.isNotEmpty())Text(err,color=Color.Red)
        if(done)Text("Activated ✓ Close and reopen app.",color=Color.Green)
        Button(onClick={if(key.trim().equals(licenseKeyFor(salon),true)){prefs.edit().putString("salon",salon.trim()).putString("license",key.trim().uppercase()).apply();done=true}else err="Wrong key for this salon name"},Modifier.fillMaxWidth().height(54.dp),colors=ButtonDefaults.buttonColors(containerColor=Gold)){Text("Activate",color=Color.Black,fontWeight=FontWeight.Bold)}
        Text("Buy license: WhatsApp PANGAS with your salon name.",color=Color.DarkGray,modifier=Modifier.padding(top=16.dp))
    }
}
fun addCloudBooking(ctx:Context,b:BookingEntity,mins:Int){val code=ctx.getSharedPreferences("pangas",Context.MODE_PRIVATE).getString("salon_code","")?:"";if(code.isNotBlank())FirebaseFirestore.getInstance().collection("salons").document(code).collection("bookings").add(hashMapOf<String,Any>("client" to b.client,"phone" to b.phone,"serviceName" to b.serviceName,"price" to b.price,"staffName" to b.staffName,"date" to b.date,"time" to b.time,"minutes" to mins,"imported" to true))}
