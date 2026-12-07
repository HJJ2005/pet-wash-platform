# Requires PowerShell 7. Writes ONLY to the independently initialized integration stack.
param(
    [string]$RuntimePath = (Join-Path $PSScriptRoot '..\.isolated'),
    [switch]$VerifyScheduledClose
)

$ErrorActionPreference = 'Stop'
$isolatedRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\.isolated'))
$resolvedRuntime = (Resolve-Path -LiteralPath $RuntimePath).Path
if ($resolvedRuntime -ne $isolatedRoot -and -not $resolvedRuntime.StartsWith($isolatedRoot + [IO.Path]::DirectorySeparatorChar)) {
    throw 'Runtime must be inside the isolated project directory.'
}
$state = Get-Content -LiteralPath (Join-Path $resolvedRuntime 'state.json') -Raw | ConvertFrom-Json
if ($state.runtime -ne $resolvedRuntime -or $state.ports.mysql -ne 13306 -or $state.ports.'pet-gateway' -ne 18080) {
    throw 'Refusing an unexpected database or gateway target.'
}
$gateway = 'http://127.0.0.1:18080/api'
$mysql = Join-Path $state.mysql_home 'bin\mysql.exe'
$db = @{host='127.0.0.1'; port=13306; username='root'; password=$state.password}
$suffix = [guid]::NewGuid().ToString('N').Substring(0,10)

function Sql([string]$statement) {
    $previous = $env:MYSQL_PWD
    $env:MYSQL_PWD = $db.password
    try {
        $result = & $mysql --protocol=tcp -h $db.host -P $db.port -u $db.username --batch --skip-column-names -e $statement
        if ($LASTEXITCODE -ne 0) { throw 'Test database statement failed.' }
        $result
    } finally {
        $env:MYSQL_PWD = $previous
    }
}

if ((Sql 'SELECT identity FROM pet_test_meta.environment LIMIT 1') -ne $state.identity) {
    throw 'Database identity mismatch. Refusing all test writes.'
}

function Request([string]$method, [string]$route, [string]$token, [int]$expect = 200, $body = $null) {
    $options = @{
        Uri = "$gateway/$route"; Method = $method; TimeoutSec = 20
        SkipHttpErrorCheck = $true; Headers = @{}
    }
    if ($token) { $options.Headers.Authorization = 'Bearer ' + $token }
    if ($null -ne $body) {
        $options.ContentType = 'application/json'
        $options.Body = $body | ConvertTo-Json -Compress
    }
    $res = Invoke-WebRequest @options
    if ($res.StatusCode -ne $expect) { throw "$method $($route.Split('?')[0]): expected HTTP $expect, received $($res.StatusCode): $($res.Content)" }
    if ($res.Content) { $res.Content | ConvertFrom-Json }
}

function Assert($actual, $expected, [string]$case) {
    if ($actual -ne $expected) { throw "$case expected=$expected actual=$actual" }
}

function Register([string]$name, [string]$password) {
    Request POST 'user/register' '' 200 @{username=$name; name='Booking QA'; password=$password}
}

function Stock { [int](Sql "SELECT COALESCE(SUM(quantity),0) FROM pet_inventory.stock_bucket WHERE dish_id=$dishId") }

function Order([int]$index, [string]$when, [int]$expect = 200, [long]$coupon = 0) {
    $route = "order/create?dishId=$dishId&count=1&serviceType=2&requestId=qa-$suffix-$index&appointmentTime=$when"
    if ($coupon) { $route += "&userCouponId=$coupon" }
    Request POST $route $customer.token $expect
}

if ($VerifyScheduledClose -and [int](Sql 'SELECT COUNT(*) FROM pet_order.orders WHERE status=1 AND order_time <= NOW() - INTERVAL 30 MINUTE') -gt 0) {
    $VerifyScheduledClose = $false
    Write-Output 'Scheduled fixture skipped because another order is already eligible for close.'
}
$adminName = "qa_admin_$suffix"
$adminPassword = 'Qa' + [guid]::NewGuid().ToString('N').Substring(0,24)
$adminAccount = Register $adminName $adminPassword
$customer = Register "qa_cust_$suffix" ('Qa' + [guid]::NewGuid().ToString('N').Substring(0,24))
Assert $customer.role CUSTOMER 'registration role'
Request GET 'order/admin/list?size=1' $customer.token 403 | Out-Null
Request GET 'order/admin/appointments' $customer.token 403 | Out-Null
Request GET 'order/stats' $customer.token 403 | Out-Null
Request GET 'report/overview' $customer.token 403 | Out-Null
Request GET 'seckill/coupon/list' $customer.token 403 | Out-Null
Request GET 'order/list' $customer.token | Out-Null
Request GET "user/$($customer.userId)" $customer.token | Out-Null
Request GET "user/$($adminAccount.userId)" $customer.token 403 | Out-Null

Sql "UPDATE pet_user.user SET role='ADMIN' WHERE id=$([long]$adminAccount.userId)" | Out-Null
$admin = Request POST "user/login?username=$adminName&password=$adminPassword" ''
Assert $admin.role ADMIN 'administrator login role'
Request GET 'order/admin/list?size=1' $admin.token | Out-Null
Request GET 'order/admin/appointments' $admin.token | Out-Null
Request GET 'order/stats' $admin.token | Out-Null
Request GET 'report/overview' $admin.token | Out-Null
Write-Output 'PASS administrator and customer route permissions'

$dish = Request POST 'catalog' $admin.token 200 @{
    name="QA booking $suffix"; category='service'; price=80; durationMinutes=30; status='ON_SALE'
}
$dishId = [long]$dish.id
if ($dishId -le 0) { throw 'Fixture catalog ID missing.' }
Sql "INSERT INTO pet_inventory.stock_bucket(dish_id,bucket_no,quantity) VALUES ($dishId,0,20)" | Out-Null
$couponId = [long](Sql "INSERT INTO pet_seckill.coupon(title,discount_amount,threshold,price,total_stock,start_time,end_time,status) VALUES('QA $suffix',10,0,0,0,NOW(),NOW()+INTERVAL 2 DAY,1); SELECT LAST_INSERT_ID()")
$ownedCoupon = [long](Sql "INSERT INTO pet_seckill.user_coupon(user_id,coupon_id,coupon_no,status,pay_status,pay_time) VALUES($([long]$customer.userId),$couponId,'qa-$suffix',1,1,NOW()); SELECT LAST_INSERT_ID()")
$slot = (Get-Date).AddDays(90).Date.AddHours(12)
$t = $slot.ToString('yyyy-MM-ddTHH:mm')
$t2 = $slot.AddMinutes(17).ToString('yyyy-MM-ddTHH:mm')
$t3 = $slot.AddMinutes(29).ToString('yyyy-MM-ddTHH:mm')
$later = $slot.AddMinutes(30).ToString('yyyy-MM-ddTHH:mm')
try {
    $first = Order 1 $t 200 $ownedCoupon
    $second = Order 2 $t2
    $third = Order 3 $t3
    Order 4 $t 409 | Out-Null
    Assert (Stock) 17 'stock after 3 bookings'
    Request POST "order/$($first.orderId)/cancel" $customer.token | Out-Null
    Request POST "order/$($first.orderId)/cancel" $customer.token 409 | Out-Null
    Assert (Sql "SELECT status FROM pet_seckill.user_coupon WHERE id=$ownedCoupon") 1 'coupon restored after customer cancel'
    $fourth = Order 4 $t 200 $ownedCoupon
    Assert (Stock) 17 'same slot can be booked after cancel'
    $otherSlot = Order 5 $later
    Assert (Stock) 16 'next slot has separate capacity'
    Write-Output 'PASS time slots, capacity, reuse and duplicate cancellation'

    $ended = Request POST "order/admin/$($second.orderId)/advance?action=cancel" $admin.token
    Assert $ended.status 6 'merchant unpaid cancellation'
    Request POST "order/$($third.orderId)/pay" $customer.token | Out-Null
    $ended = Request POST "order/admin/$($third.orderId)/advance?action=cancel" $admin.token
    Assert $ended.status 7 'merchant paid cancellation'
    Assert $ended.payStatus 2 'merchant simulated refund payment status'
    Request POST "order/admin/$($third.orderId)/advance?action=cancel" $admin.token 409 | Out-Null
    Assert (Stock) 18 'merchant cancelled stock'
    Write-Output 'PASS merchant unpaid cancellation and paid simulated refund'

    Request POST "order/$($fourth.orderId)/pay" $customer.token | Out-Null
    Sql "UPDATE pet_inventory.stock_bucket SET dish_id=-$dishId WHERE dish_id=$dishId" | Out-Null
    try {
        Request POST "order/$($fourth.orderId)/refund" $customer.token 500 | Out-Null
        $unchanged = Request GET "order/$($fourth.orderId)" $customer.token
        Assert $unchanged.status 2 'refund failure rolls back order'
        Assert $unchanged.payStatus 1 'refund failure rolls back payment status'
        Assert (Sql "SELECT status FROM pet_seckill.user_coupon WHERE id=$ownedCoupon") 2 'refund failure rolls back released coupon'
    } finally {
        Sql "UPDATE pet_inventory.stock_bucket SET dish_id=$dishId WHERE dish_id=-$dishId" | Out-Null
    }
    Request POST "order/$($fourth.orderId)/refund" $customer.token | Out-Null
    Request POST "order/$($fourth.orderId)/refund" $customer.token 409 | Out-Null
    Assert (Sql "SELECT status FROM pet_seckill.user_coupon WHERE id=$ownedCoupon") 1 'coupon restored after refund'
    Assert (Stock) 19 'refund restores exactly one'
    Write-Output 'PASS real Seata rollback, coupon restoration, refund retry and duplicate'

    $paidDay = (Get-Date).Date.AddDays(-5).ToString('yyyy-MM-dd')
    $refundDay = (Get-Date).Date.AddDays(-4).ToString('yyyy-MM-dd')
    $before = (Request GET 'order/stats' $admin.token).daily
    $refundId = [long]$fourth.orderId
    $times = (Sql "SELECT CONCAT(pay_time,'|',refund_time) FROM pet_order.orders WHERE id=$refundId").Split('|')
    try {
        Sql "UPDATE pet_order.orders SET pay_time='$paidDay 12:00:00', refund_time='$refundDay 12:00:00' WHERE id=$refundId" | Out-Null
        $after = (Request GET 'order/stats' $admin.token).daily
        $paidDelta = ($after | Where-Object day -eq $paidDay).revenue - ($before | Where-Object day -eq $paidDay).revenue
        $refundDelta = ($after | Where-Object day -eq $refundDay).revenue - ($before | Where-Object day -eq $refundDay).revenue
        Assert $paidDelta 70 'revenue tracks payment date'
        Assert $refundDelta -70 'revenue tracks refund date'
        Write-Output 'PASS payment and refund on different days in admin reporting'
    } finally {
        Sql "UPDATE pet_order.orders SET pay_time='$($times[0])', refund_time='$($times[1])' WHERE id=$refundId" | Out-Null
    }

    if ($VerifyScheduledClose) {
        Request POST "order/$($otherSlot.orderId)/cancel" $customer.token | Out-Null
        $expiring = Order 6 $later 200 $ownedCoupon
        Sql "UPDATE pet_order.orders SET order_time=NOW()-INTERVAL 31 MINUTE WHERE id=$([long]$expiring.orderId)" | Out-Null
        Write-Output "Scheduled fixture order ID: $($expiring.orderId)"
        $closed = $null
        for ($attempt = 0; $attempt -lt 36; $attempt++) {
            $closed = Request GET "order/$($expiring.orderId)" $customer.token
            if ($closed.status -eq 6) { break }
            Start-Sleep -Seconds 8
        }
        Assert $closed.status 6 'XXL-JOB closes expired unpaid order'
        Assert (Sql "SELECT status FROM pet_seckill.user_coupon WHERE id=$ownedCoupon") 1 'XXL-JOB restores coupon'
        Assert (Stock) 20 'XXL-JOB restores stock'
        Write-Output 'PASS XXL-JOB closes only eligible order and restores resources'
    } else {
        Request POST "order/$($otherSlot.orderId)/cancel" $customer.token | Out-Null
        Assert (Stock) 20 'all test reservations released'
    }

    $concurrentSlot = $slot.AddHours(3).ToString('yyyy-MM-ddTHH:mm')
    $attempts = foreach ($i in 1..4) {
        $account = Register "qa_par${i}_$suffix" ('Qa' + [guid]::NewGuid().ToString('N').Substring(0,24))
        @{
            token = $account.token
            uri = "$gateway/order/create?dishId=$dishId&count=1&serviceType=2&requestId=par-$suffix-$i&appointmentTime=$concurrentSlot"
        }
    }
    $results = @($attempts | ForEach-Object -Parallel {
        $response = Invoke-WebRequest -Method Post -Uri $_.uri -Headers @{Authorization=('Bearer '+$_.token)} -SkipHttpErrorCheck -TimeoutSec 20
        [pscustomobject]@{code=$response.StatusCode; token=$_.token; data=($response.Content | ConvertFrom-Json)}
    } -ThrottleLimit 4)
    $booked = @($results | Where-Object code -eq 200)
    $rejected = @($results | Where-Object code -eq 409)
    try {
        Assert $booked.Count 3 'under concurrency three bookings succeed'
        Assert $rejected.Count 1 'under concurrency one booking is rejected'
        Assert (Stock) 17 'concurrent bookings deduct exactly three units'
        Write-Output 'PASS concurrent customers cannot overbook the same slot'
    } finally {
        foreach ($booking in $booked) {
            Request POST "order/$($booking.data.orderId)/cancel" $booking.token | Out-Null
        }
    }
    Assert (Stock) 20 'concurrent fixtures released'
} finally {
    Request PUT "catalog/$dishId" $admin.token 200 @{status='OFF_SHELF'} | Out-Null
    Sql "UPDATE pet_seckill.coupon SET status=0 WHERE id=$couponId; UPDATE pet_user.user SET role='CUSTOMER' WHERE id=$([long]$adminAccount.userId)" | Out-Null
}
