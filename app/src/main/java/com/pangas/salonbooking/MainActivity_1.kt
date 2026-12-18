package com.pangas.salonbooking

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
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

val Gold = Color(0xFFFFC107); val Dark = Color(0xFF0F0F14); val CardDark = Color(0xFF1C1C24)

// ---------- ROOM ----------
@Entity(tableName="services") data class ServiceEntity(@PrimaryKey(autoGenerate=true) val id:Int=0, val name:String, val price:Int, val minutes:Int)
@Entity(tableName="staff") data class StaffEntity(@PrimaryKey(autoGenerate=true) val id:Int=0, val name:String, val commission:Int)
@Entity(tableName="bookings") data class BookingEntity(
    @PrimaryKey(autoGenerate=true) val id:Int=0, val client:String, val phone:String,
    val serviceName:String, val price:Int, val staffName:String, val commission:Int,
    val date:String, val time:String, val paid:Boolean=false, val done:Boolean=false
)
@Dao interface SalonDao {
    @Query("SELECT * FROM services ORDER BY id") fun services(): Flow<List<ServiceEntity>>
    @Query("SELECT * FROM staff ORDER BY id") fun staff(): Flow<List<StaffEntity>>
    @Query("SELECT * FROM bookings ORDER BY date,time") fun bookings(): Flow<List<BookingEntity>>
    @Insert suspend fun insertService(s:ServiceEntity); @Insert suspend fun insertStaff(s:StaffEntity); @Insert suspend fun insertBooking(b:BookingEntity)
    @Update suspend fun updateBooking(b:BookingEntity); @Delete suspend fun deleteBooking(b:BookingEntity)
    @Query("SELECT COUNT(*) FROM services") suspend fun serviceCount():Int
}
@Database(entities=[ServiceEntity::class,StaffEntity::class,BookingEntity::class], version=1, exportSchema=false)
abstract class SalonDb : RoomDatabase(){ abstract fun dao():SalonDao
    companion object{ @Volatile var INSTANCE:SalonDb?=null
        fun get(ctx:Context)=INSTANCE?:synchronized(this){ Room.databaseBuilder(ctx.applicationContext,SalonDb::class.java,"pangas_salon.db").build().also{INSTANCE=it} }
    }
}

class MainActivity:ComponentActivity(){ override fun onCreate(s:Bundle?){ super.onCreate(s); setContent{ SalonApp() } } }

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun SalonApp(){
    val ctx=LocalContext.current; val dao=remember{SalonDb.get(ctx).dao()}
    val scope=rememberCoroutineScope()
    val prefs=remember{ctx.getSharedPreferences("pangas",Context.MODE_PRIVATE)}
    var unlocked by remember{mutableStateOf(false)}
    var tab by remember{mutableIntStateOf(0)}; var showAdd by remember{mutableStateOf(false)}
    val today=SimpleDateFormat("yyyy-MM-dd",Locale.getDefault()).format(Date())

    LaunchedEffect(Unit){ if(dao.serviceCount()==0){
        listOf(ServiceEntity(name="Haircut",price=80,minutes=30),ServiceEntity(name="Fade + Beard",price=120,minutes=45),ServiceEntity(name="Braids",price=350,minutes=180),ServiceEntity(name="Wig Install",price=250,minutes=60),ServiceEntity(name="Nails - Gel",price=180,minutes=60),ServiceEntity(name="Relaxer",price=200,minutes=90)).forEach{dao.insertService(it)}
        listOf(StaffEntity(name="Thabo",commission=40),StaffEntity(name="Naledi",commission=45),StaffEntity(name="Sipho",commission=40)).forEach{dao.insertStaff(it)}
    }}
    val services by dao.services().collectAsStateWithLifecycle(emptyList())
    val staff by dao.staff().collectAsStateWithLifecycle(emptyList())
    val bookings by dao.bookings().collectAsStateWithLifecycle(emptyList())

    MaterialTheme(colorScheme=darkColorScheme(primary=Gold,background=Dark,surface=CardDark)){
        if(!unlocked){ PinScreen(prefs){unlocked=true}; return@MaterialTheme }
        Scaffold(containerColor=Dark,
            topBar={TopAppBar(title={Column{Text("PANGAS",color=Gold,fontWeight=FontWeight.Black,fontSize=22.sp);Text("Salon Booking v2",color=Color.Gray,fontSize=12.sp)}},
                actions={IconButton(onClick={unlocked=false}){Icon(Icons.Default.Lock,null,tint=Gold)}},
                colors=TopAppBarDefaults.topAppBarColors(containerColor=Dark))},
            floatingActionButton={if(tab<=1) FloatingActionButton(onClick={showAdd=true},containerColor=Gold){Icon(Icons.Default.Add,null,tint=Color.Black)}},
            bottomBar={NavigationBar(containerColor=CardDark){
                listOf("Today" to Icons.Default.Home,"Bookings" to Icons.Default.DateRange,"Services" to Icons.Default.ContentCut,"Staff" to Icons.Default.Person,"Money" to Icons.Default.AttachMoney).forEachIndexed{i,(l,icon)->
                    NavigationBarItem(selected=tab==i,onClick={tab=i},icon={Icon(icon,null)},label={Text(l,fontSize=10.sp)})}
            }}
        ){pad-> Box(Modifier.padding(pad).fillMaxSize()){
            when(tab){
                0->Dashboard(bookings.filter{it.date==today},dao,scope)
                1->BookingList(bookings,dao,scope)
                2->ServiceList(services){scope.launch{dao.insertService(it)}}
                3->StaffList(staff,bookings){scope.launch{dao.insertStaff(it)}}
                4->Money(bookings,prefs)
            }}}
        if(showAdd && services.isNotEmpty() && staff.isNotEmpty())
            AddBooking(services,staff,today,{showAdd=false}){scope.launch{dao.insertBooking(it)};showAdd=false}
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

@Composable fun Dashboard(today:List<BookingEntity>,dao:SalonDao,scope:CoroutineScope){
    LazyColumn(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        item{Row(horizontalArrangement=Arrangement.spacedBy(12.dp)){Stat("Today","${today.size}",Modifier.weight(1f));Stat("Expected","R${today.sumOf{it.price}}",Modifier.weight(1f));Stat("Paid","R${today.filter{it.paid}.sumOf{it.price}}",Modifier.weight(1f))}}
        item{Text("Today's Appointments",fontWeight=FontWeight.Bold,fontSize=18.sp,color=Color.White)}
        items(today,key={it.id}){BookingCard(it,dao,scope)}
        if(today.isEmpty())item{Text("No bookings today. Tap + to add.",color=Color.Gray)}
    }
}
@Composable fun BookingCard(b:BookingEntity,dao:SalonDao,scope:CoroutineScope){
    val ctx=LocalContext.current
    Card(colors=CardDefaults.cardColors(containerColor=CardDark),shape=RoundedCornerShape(16.dp)){Column(Modifier.padding(16.dp)){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Column{Text(b.client,fontWeight=FontWeight.Bold,color=Color.White,fontSize=17.sp);Text("${b.serviceName} • ${b.staffName}\n${b.date}",color=Color.Gray)}
            Column(horizontalAlignment=Alignment.End){Text(b.time,color=Gold,fontWeight=FontWeight.Bold);Text("R${b.price}",color=Color.White)}
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp),modifier=Modifier.horizontalScroll(rememberScrollState())){
            FilterChip(b.paid,{scope.launch{dao.updateBooking(b.copy(paid=!b.paid))}},label={Text(if(b.paid)"Paid ✓" else "Mark Paid")})
            FilterChip(b.done,{scope.launch{dao.updateBooking(b.copy(done=!b.done))}},label={Text(if(b.done)"Done ✓" else "Done")})
            OutlinedButton(onClick={val msg="Hi ${b.client}, reminder: ${b.serviceName} on ${b.date} at ${b.time}. See you soon!";ctx.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://wa.me/27${b.phone.drop(1)}?text=${Uri.encode(msg)}")))}){Text("WhatsApp")}
            IconButton(onClick={scope.launch{dao.deleteBooking(b)}}){Icon(Icons.Default.Delete,null,tint=Color.Red)}
        }
    }}
}
@Composable fun BookingList(bookings:List<BookingEntity>,dao:SalonDao,scope:CoroutineScope){
    var q by remember{mutableStateOf("")}
    LazyColumn(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        item{Text("All Bookings",fontWeight=FontWeight.Bold,fontSize=20.sp,color=Color.White)}
        item{OutlinedTextField(q,{q=it},label={Text("Search client / phone")},modifier=Modifier.fillMaxWidth())}
        items(bookings.filter{it.client.contains(q,true)||it.phone.contains(q)},key={it.id}){BookingCard(it,dao,scope)}
    }
}
@Composable fun ServiceList(services:List<ServiceEntity>,onAdd:(ServiceEntity)->Unit){
    var name by remember{mutableStateOf("")};var price by remember{mutableStateOf("")};var mins by remember{mutableStateOf("30")}
    LazyColumn(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
        item{Text("Services & Prices",fontWeight=FontWeight.Bold,fontSize=20.sp,color=Color.White)}
        items(services,key={it.id}){s->Card(colors=CardDefaults.cardColors(containerColor=CardDark)){Row(Modifier.padding(16.dp).fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Column{Text(s.name,color=Color.White,fontWeight=FontWeight.Bold);Text("${s.minutes} min",color=Color.Gray)};Text("R${s.price}",color=Gold,fontWeight=FontWeight.Bold)}}}}
        item{OutlinedTextField(name,{name=it},label={Text("New service")},modifier=Modifier.fillMaxWidth())}
        item{Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){OutlinedTextField(price,{price=it},label={Text("Price R")},modifier=Modifier.weight(1f));OutlinedTextField(mins,{mins=it},label={Text("Minutes")},modifier=Modifier.weight(1f))}}
        item{Button(onClick={if(name.isNotBlank()){onAdd(ServiceEntity(name=name,price=price.toIntOrNull()?:0,minutes=mins.toIntOrNull()?:30));name="";price=""}},Modifier.fillMaxWidth(),colors=ButtonDefaults.buttonColors(containerColor=Gold)){Text("Add Service",color=Color.Black)}}
    }
}
@Composable fun StaffList(staff:List<StaffEntity>,bookings:List<BookingEntity>,onAdd:(StaffEntity)->Unit){
    var name by remember{mutableStateOf("")};var comm by remember{mutableStateOf("40")}
    LazyColumn(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        item{Text("Staff & Commission",fontWeight=FontWeight.Bold,fontSize=20.sp,color=Color.White)}
        items(staff,key={it.id}){s->val earned=bookings.filter{it.staffName==s.name&&it.paid}.sumOf{it.price}
            Card(colors=CardDefaults.cardColors(containerColor=CardDark)){Column(Modifier.padding(16.dp)){Text(s.name,color=Color.White,fontWeight=FontWeight.Bold,fontSize=17.sp);Text("Commission: ${s.commission}%",color=Color.Gray);Text("Sales paid: R$earned • Due: R${earned*s.commission/100}",color=Gold)}}}
        item{OutlinedTextField(name,{name=it},label={Text("Staff name")},modifier=Modifier.fillMaxWidth())}
        item{OutlinedTextField(comm,{comm=it},label={Text("Commission %")},modifier=Modifier.fillMaxWidth())}
        item{Button(onClick={if(name.isNotBlank()){onAdd(StaffEntity(name=name,commission=comm.toIntOrNull()?:40));name=""}},Modifier.fillMaxWidth(),colors=ButtonDefaults.buttonColors(containerColor=Gold)){Text("Add Staff",color=Color.Black)}}
    }
}
@Composable fun Money(bookings:List<BookingEntity>,prefs:android.content.SharedPreferences){
    val paid=bookings.filter{it.paid}.sumOf{it.price};val owing=bookings.filter{!it.paid}.sumOf{it.price}
    var salon by remember{mutableStateOf(prefs.getString("salon","My Salon")?:"My Salon")}
    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("Money Report",fontWeight=FontWeight.Bold,fontSize=20.sp,color=Color.White)
        Stat("Total Paid","R$paid",Modifier.fillMaxWidth());Stat("Unpaid / Owing","R$owing",Modifier.fillMaxWidth());Stat("Total Bookings","${bookings.size}",Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp));Text("Salon Settings",color=Gold,fontWeight=FontWeight.Bold)
        OutlinedTextField(salon,{salon=it},label={Text("Salon name")},modifier=Modifier.fillMaxWidth())
        Button(onClick={prefs.edit().putString("salon",salon).apply()},Modifier.fillMaxWidth(),colors=ButtonDefaults.buttonColors(containerColor=Gold)){Text("Save Salon Name",color=Color.Black)}
        Text("License: PANGAS-SALON • Owner: $salon\nData saved offline in Room database. Uninstalling deletes data — backup coming in v3.",color=Color.Gray,fontSize=12.sp)
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable fun AddBooking(services:List<ServiceEntity>,staff:List<StaffEntity>,today:String,onDismiss:()->Unit,onSave:(BookingEntity)->Unit){
    var client by remember{mutableStateOf("")};var phone by remember{mutableStateOf("")};var time by remember{mutableStateOf("10:00")};var date by remember{mutableStateOf(today)}
    var service by remember{mutableStateOf(services.first())};var worker by remember{mutableStateOf(staff.first())}
    AlertDialog(onDismissRequest=onDismiss,confirmButton={Button(onClick={if(client.isNotBlank())onSave(BookingEntity(client=client,phone=phone,serviceName=service.name,price=service.price,staffName=worker.name,commission=worker.commission,date=date,time=time))},colors=ButtonDefaults.buttonColors(containerColor=Gold)){Text("Save",color=Color.Black)}},
    dismissButton={TextButton(onClick=onDismiss){Text("Cancel")}},title={Text("New Booking")},
    text={Column(verticalArrangement=Arrangement.spacedBy(10.dp),modifier=Modifier.verticalScroll(rememberScrollState())){
        OutlinedTextField(client,{client=it},label={Text("Client name")});OutlinedTextField(phone,{phone=it},label={Text("Phone 082...")})
        OutlinedTextField(date,{date=it},label={Text("Date yyyy-MM-dd")});OutlinedTextField(time,{time=it},label={Text("Time HH:mm")})
        Text("Service",color=Gold);services.forEach{FilterChip(service==it,{service=it},label={Text("${it.name} R${it.price}")})}
        Text("Staff",color=Gold);staff.forEach{FilterChip(worker==it,{worker=it},label={Text(it.name)})}
    }})
}