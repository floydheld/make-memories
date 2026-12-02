using System.Diagnostics;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;

int batchSize = 1000;
Dictionary<string, string> cameraAliases = new Dictionary<string, string>()
{
    { "SM-G970F", "Galaxy S10e" },
    { "SM-G973F", "Galaxy S10" },
    { "LE2123", "OnePlus 9 Pro" },
    { "KB2003", "OnePlus 8T" },
    { "X-T4", "Fujifilm X-T4" },
    { "TG-820", "Olympus Tough TG-820" },
    { "E5823", "Xperia Z5 Compact" },
    { "SM-G903F", "Galaxy S5 Neo" },
    { "EML-L29", "Huawei P20" },
    { "STF-L09", "Honor 9" },
    { "ANE-LX1", "Huawei P20 Lite" },
    { "MSHW0121", "Microsoft webcam" },
    { "DMC-GM5", "Panasonic Lumix DMC-GM5" },
    { "HUAWEI MT7-L09", "Huawei Ascend Mate7" },
    { "GT-I9195", "Galaxy S4 Mini" },
    { "NEM-L51", "Huawei Honor 5C" },
    { "DSC-RX100", "Sony RX100" },
    { "GT-I9100", "Galaxy S2" },
    { "SJ4000WIFI", "SJcam action camera" },
    { "GT-I8260", "Galaxy Core" },
    { "DSC-W17", "Cybershot DSC-W17" },
    { "GT-I8160", "Galaxy Ace 2" },
    { "EX-H10", "Casio Exilim Ex-h10" },
    { "LG-D855", "LG G3" },
    { "D5803", "Xperia Z3 Compact" },
    { "PLK-L01", "Honor 7" },
    { "DSC-RX100M3", "Sony RX100 III" },
    { "Canon EOS 5D Mark III", "Canon EOS 5D III" },
    { "Canon PowerShot SX260 HS", "Powershot Sx260 HS" },
    { "COOLPIX P7800", "Coolpix P7800" },
    { "NIKON D750", "Nikon D750" },
    { "SHIELD Tablet K1", "Shield K1" },
    { "Canon EOS 5D Mark IV", "Canon EOS 5D IV" },
    { "GT-S7710", "Galaxy Xcover 2" },
    { "GT-I9000", "Galaxy S1" },
    { "GT-I8190", "Galaxy S3 Mini" },
    { "NIKON D5300", "Nikon D5300" },
    { "LG-E430", "G Optimus L3 II" },
    { "X-S1", "Lumix DMC-XS1" },
    { "DMC-FX37", "Lumix DMC-FX37" },
    { "GT-S5830", "Galaxy Ace" },
    { "u1040,S1040", "Olympus Mju 1040" },
    { "SGH-i900", "Samsung Omnia" },
    { "SP-2000", "Fuji SP-2000" },
    { "DMC-LX2", "Lumix DMC-LX2" },
    { "SAMSUNG ES25, ES27 / VLUU ES25, ES27 / SAMSUNG SL45", "SAMSUNG ES25" },
    { "EX-S600", "Casio EXILIM EX-S600" },
    { "DMC-FS10", "Lumix DMC-FS10" },
    { "DSC-TX5", "Cybershot DSC-TX5" },
    { "DSC-W330", "Cybershot DSC-W330" },
    { "U10i", "Sony Ericsson Aino" },
    { "COOLPIX S210", "Coolpix S210" },
    { "W995", "Sony Ericsson W995" },
    { "SAMSUNG PL50 / VLUU PL50 / SAMSUNG SL202", "Samsung SL202" },
    { "VLUU ST50/ SAMSUNG ST50", "Samsung ST50" },
    { "DMC-FS6", "Lumix DMC-FS6" },
    { "DSC-W130", "Cybershot DSC-W130" },
    { "DSLR-A350", "Sony Alpha 350" },
    { "EX-Z350", "Casio Exilim EX-Z350" },
    { "EX-Z35", "Casio Exilim EX-Z35" },
    { "DiMAGE X50", "Konica Minolta DiMAGE X50" },
    { "EX-Z77", "Casio Exilim EX-Z77" },
    { "N82", "Nokia N82" },
    { "PENTAX K10D", "Pentax K10D DSLR" },
    { "3110c", "Nokia 3110c" },
    { "u1010,S1010", "Olympus Mju 1010" },
    { "DSC-T33", "Cybershot DSC T33" },
    { "DMC-FX35", "Lumix DMC-FX35" },
    { "Pixel 6a", "Pixel 6a" },
    { "iPhone 12 Pro", "iPhone 12 Pro" },
    { "OnePlus 12", "OnePlus 12" },
    { "Galaxy Z Flip6", "Galaxy Z Flip6" },
    { "Galaxy S23 Ultra", "Galaxy S23 Ultra" },
    { "Moto G (5) Plus", "Moto G (5) Plus" },
    { "HERO7 Black", "Hero 7 Black" },
    { "Pixel", "Pixel" },
    { "Lumia 1320", "Lumia 1320" },
    { "BlackBerry 9720", "BlackBerry 9720" },
    { "HERO4 Black", "Hero 4 Black" },
    { "Canon IXUS 300 HS", "Canon IXUS 300 HS" },
    { "Canon PowerShot G1 X", "Canon Powershot G1 X" },
    { "Canon EOS 500D", "Canon EOS 500D" },
    { "FinePix JX500", "FinePix JX500" },
    { "Canon PowerShot SX210 IS", "Canon Powershot SX210 IS" },
    { "NIKON D5100", "Nikon D5100" },
    { "NIKON D300", "Nikon D300" },
    { "NIKON D80", "Nikon D80" },
    { "NIKON 1 V1", "Nikon 1 V1" },
    { "Canon PowerShot A3000 IS", "Canon Powershot A3000 IS" },
    { "Canon IXUS 115 HS", "Canon IXUS 115 HS" },
    { "Canon EOS 450D", "Canon EOS 450D" },
    { "NIKON D3000", "Nikon D3000" },
    { "Canon PowerShot SD1100 IS", "Canon Powershot SD1100 IS" },
    { "FinePix S2500HD", "FinePix S2500HD" },
    { "Canon DIGITAL IXUS 95 IS", "Canon IXUS 95 IS" },
    { "NIKON D700", "Nikon D700" },
    { "FinePix AV130", "FinePix AV130" },
    { "NIKON D50", "Nikon D50" },
    { "NintendoDS", "Nintendo DS" },
    { "FinePix Z10fd", "FinePix Z10fd" },
    { "FinePix J27 J28 J29", "FinePix J27" },
    { "Canon EOS 550D", "Canon EOS 550D" },
    { "Canon EOS 1000D", "Canon EOS 1000D" },
    { "Canon PowerShot SX200 IS", "Canon Powershot SX200 IS" },
    { "COOLPIX S203", "Coolpix S203" },
    { "NIKON D40", "Nikon D40" },
    { "COOLPIX S220", "Coolpix S220" },
    { "iPhone 3GS", "iPhone 3GS" },
    { "Canon DIGITAL IXUS 75", "Canon IXUS 75" },
    { "COOLPIX S510", "Coolpix S510" },
    { "Canon DIGITAL IXUS 800 IS", "Canon IXUS 800 IS" },
    { "Canon EOS 400D DIGITAL", "Canon EOS 400D" },
    { "NIKON D60", "NikonD60" },
    { "DMC-FX12", "Lumix DMC-FX12" },
    { "Canon DIGITAL IXUS 40", "Canon IXUS 40" },
    { "Canon DIGITAL IXUS 55", "Canon IXUS 55" },
    { "KODAK C360 ZOOM DIGITAL CAMERA", "Kodak Easyshare C360" },
    { "FE220,X785", "Olympus FE-220" },
    { "E3200", "Coolpix 3200" },
    { "EX-Z4", "Casio Exilim EX-Z4" },
    { "T700", "Sony Ericsson T700" },
    { "VQ7200Z", "Medion MD 85700" },
    { "DMC-FS3", "Lumix DMC-FS3" },
    { "DMC-TZ5", "Lumix DMC-TZ5" },
    { "5200", "Nokia 5200" },
    { "HP PhotoSmart R707 (V01.00)+", "HP Photosmart R707" },
    { "Canon PowerShot A430", "Canon Powershot A430" },
    { "DMC-FX30", "Lumix DMC-FX30" },
    { "PENTAX K100D Super", "Pentax K100D Super" },
    { "DC3301", "DC3301" },
    { "Digimax L85", "Samsung L85" },
    { "FE210,X775", "Olympus FE-210" },
    { "DSC-W55", "Cybershot DSC-W55" },
    { "COOLPIX L10", "Coolpix L10" },
    { "EX-Z75", "Casio Exilim Ex-Z75" },
    { "EX-Z5", "Casio Exilim Ex-Z5 " },
    { "Canon EOS 40D", "Canon EOS 40D" },
    { "Digital Cam", "Digital Cam" },
    { "W700i", "Sony Ericsson W700i" },
    { "<KENOX S630  / Samsung S630>", "Samsung KENOX S630" },
    { "EX-Z1000", "Exilim EX-Z1000" },
    { "NIKON D70", "Nikon D70" },
    { "Canon EOS 350D DIGITAL", "Canon EOS 350D" },
    { "EX-Z60", "Casio Exilim EX-Z60" },
    { "C720UZ", "Olympus C-720 Ultra Zoom" },
    { "EX-Z750", "Casio Exilim Zoom EX-Z750" },
    { "E4600", "Coolpix 4600" },
    { "EX-Z55", "Casio Exilim EX-Z55" },
    { "KODAK EASYSHARE Z8612 IS Digital Camera", "Kodak EasyShare Z8612 IS" },
    { "KODAK EASYSHARE C433 ZOOM DIGITAL CAMERA", "Kodak Easyshare C433" },
    { "EX-S770", "Casio Exilim EX-S770" },
    { "NIKON D200", "Nikon D200" },
    { "Canon EOS 10D", "Canon EOS 10D" },
    { "5M DSC", "5M DSC" },
    { "DSC-W5", "Cybershot DSC-W5" },
    { "< Digimax U-CA 5, Kenox U-CA 5 / Kenox U-CA 50 >", "Samsung Digimax U-CA 5" },
    { "Canon DIGITAL IXUS 50", "Canon IXUS 50" },
    { "u-miniS,StylusVS", "Olympus u-mini" },
    { "Canon DIGITAL IXUS 430", "Canon IXUS 430" },
    { "DiMAGE A1", "Minolta Dimage A1" },
    { "E3100", "Coolpix E3100" },
    { "CYBERSHOT", "Sony Cybershot" },
    { "DSC-S60", "Cybershot DSC S60" },
    { "PENTAX Optio S45", "Pentax Optio S45" },
    { "Canon PowerShot A60", "Canon Powershot A60" },
    { "Canon EOS 300D DIGITAL", "Canon EOS 300D" },
    { "5MP-9A3", "5MP-9A3" },
    { "DC-8300", "Traveler DC-8300" },
    { "u20D,S400D,u400D", "Olympus S400D" },
    { "DSC-P93A", "Cybershot DSC-P93A" },
    { "Canon PowerShot A80", "Canon Powershot A80" },
    { "QV-R40", "Casio QV-R40" },
    { "KODAK EASYSHARE C300 DIGITAL CAMERA", "Kodak Easyshare C300" },
    { "Konica Digital Camera KD-510Z", "Konica KD-510Z" },
    { "E5000", "Nikon Coolpix 5000" },
    { "FC-S3", "Kyocera Finecam S3" },
    { "Canon PowerShot G2", "Canon Powershot G2" },
    { "EX-Z40", "Casio Exilim EX-Z40" },
    { "NV-GS70", "Panasonic NV-GS70" },
    { "E2100", "Nikon Coolpix 2100" },
    { "DiMAGE 7", "Minolta DiMAGE 7" },
    { "PENTAX Optio S4", "Pentax Optio S4" },
    { "E885", "Nikon Coolpix 885" },
    { "Canon DIGITAL IXUS v", "Canon IXUS v" },
    { "X-2,C-50Z", "Olympus C-50 Zoom" },
    { "FinePixA201", "Finepix A201" },
    { "SM-G965F", "Samsung Galaxy S9+" },
    { "iPhone 4", "iPhone 4" },
    { "iPhone 6", "iPhone 6" },
    { "LG-D620r", "LG G2 mini" },
    { "U8815", "Huawei Ascend G300" },
    { "ILCE-7M3", "Sony Alpha 7 III" },
};


try
{
    int processedCount = 0;
    int skippedCount = 0;
    HashSet<string> cameras = new HashSet<string>();
    Console.WriteLine($"Page size: {batchSize}");
    int currentPage = 1;
    int itemsInThisBatch = 0;
    HttpClient client = new HttpClient();
    client.DefaultRequestHeaders.Clear();
    client.DefaultRequestHeaders.Add("x-api-key", apiKey);
    client.DefaultRequestHeaders.Accept.Add(new MediaTypeWithQualityHeaderValue("application/json"));
    while (true)
    {
        Console.WriteLine($"Fetching page {currentPage}");
        // Construct the payload to request the specific page window
        var searchPayload = new
        {
            page = currentPage,
            size = batchSize,
            take = batchSize, // Fallback schema mapping
            withExif = true
        };
        HttpResponseMessage response = await client.PostAsJsonAsync($"{instanceUrl}/search/metadata", searchPayload);

        if (!response.IsSuccessStatusCode)
        {
            string errorContent = await response.Content.ReadAsStringAsync();
            Console.WriteLine($"[ERROR] API request failed with status code: {response.StatusCode}");
            Console.WriteLine($"Server Response: {errorContent}");
            return;
        }

        string jsonString = await response.Content.ReadAsStringAsync();
        using (JsonDocument doc1 = JsonDocument.Parse(jsonString))
        {
            // The new search API bundles assets inside an "assets" root object block containing an "items" array
            JsonElement root = doc1.RootElement;
            JsonElement itemsArray;

            if (root.TryGetProperty("assets", out JsonElement assetsBlock) && assetsBlock.TryGetProperty("items", out JsonElement items))
            {
                itemsArray = items;
            }
            else if (root.ValueKind == JsonValueKind.Array)
            {
                itemsArray = root; // Fallback structure safety
            }
            else
            {
                Console.WriteLine("[ERROR] Could not resolve the assets array layout in the JSON body.");
                return;
            }
            itemsInThisBatch = itemsArray.GetArrayLength();
            if (itemsInThisBatch == 0)
            {
                break;
            }

            int c = 0;
            Console.Write($"{c:d3}");
            foreach (JsonElement asset in itemsArray.EnumerateArray())
            {
                // Print progress in place
                Console.Write($"\b\b\b{c:d3}");
                c++;
                try
                {
                    string? assetId = asset.GetProperty("id").GetString();
                    if (string.IsNullOrEmpty(assetId))
                    {
                        Console.WriteLine("[WARNING] Asset without an ID encountered, skipping.");
                        continue;
                    }
                    string? originalPath = asset.GetProperty("originalPath").GetString();
                    if (string.IsNullOrEmpty(originalPath))
                    {
                        Console.WriteLine("[WARNING] Asset without a path encountered, skipping.");
                        continue;
                    }

                    string descCurr = "";
                    string camera = "";
                    string make = "";
                    if (asset.TryGetProperty("exifInfo", out JsonElement exifElement) && exifElement.ValueKind == JsonValueKind.Object)
                    {
                        // 2. Now check inside exifInfo for the description string
                        if (exifElement.TryGetProperty("description", out JsonElement descElement1) && descElement1.ValueKind == JsonValueKind.String)
                        {
                            descCurr = descElement1.GetString() ?? "";
                        }
                        if (exifElement.TryGetProperty("make", out JsonElement descElement2) && descElement2.ValueKind == JsonValueKind.String)
                        {
                            make = descElement2.GetString() ?? "";
                        }
                        if (exifElement.TryGetProperty("model", out JsonElement descElement3) && descElement3.ValueKind == JsonValueKind.String)
                        {
                            camera = descElement3.GetString() ?? "";
                            if (!string.IsNullOrEmpty(camera) && !cameras.Contains(camera) && !cameraAliases.ContainsKey(camera))
                            {
                                cameras.Add("{ \"" + camera + "\", \"XXXXXXXXXXXXXX\" }," + "   // https://www.google.com/search?q=" + Uri.EscapeDataString(make + " " + camera));
                            }
                        }
                    }
                    else
                    {
                        Console.WriteLine($"[WARNING] Asset {assetId} does not contain exifInfo, skipping.");
                        continue;
                    }

                    string[] pathParts = originalPath.Split('/', StringSplitOptions.RemoveEmptyEntries);
                    if (pathParts.Length < 2)
                    {
                        Console.WriteLine($"[WARNING] Asset path '{originalPath}' does not contain a parent folder, skipping.");
                        continue;
                    }

                    string desc = string.Join("/", pathParts.Take(pathParts.Count() - 1));
                    if (!string.IsNullOrWhiteSpace(camera))
                    {
                        if (cameraAliases.ContainsKey(camera))
                        {
                            desc += $" ({cameraAliases[camera]})";
                        }
                        else
                        {
                            desc += $" ({camera})";
                        }
                    }
                    if (descCurr == desc)
                    {
                        skippedCount++;
                        continue;
                    }

                    var updatePayload = new
                    {
                        description = desc
                    };
                    string targetUrl = $"{instanceUrl}/assets/{assetId}";
                    response = await client.PutAsJsonAsync(targetUrl, updatePayload);
                    if (!response.IsSuccessStatusCode)
                    {
                        string errorContent = await response.Content.ReadAsStringAsync();
                        Console.WriteLine($"  -> Failed to update asset {assetId}. Status: {response.StatusCode}");
                        Console.WriteLine($"     Details: {errorContent}");
                    }
                    else
                    {
                        Console.WriteLine($"  -> Description updated to: '{desc}'");
                        processedCount++;
                    }
                }
                catch (Exception ex)
                {
                    Console.WriteLine($"  -> Error: {ex.Message}");
                }
            }
            Console.Write($"\b\b\b   \b\b\b");
        }

        if (itemsInThisBatch < batchSize)
        {
            break;
        }
        currentPage++;
    }
    Console.WriteLine($"\n\n{string.Join("\n", cameras)}");
    Console.WriteLine($"\n\nCompleted database sync. Processed {processedCount} assets successfully.");
    Console.WriteLine($"Skipped {skippedCount} assets that already had the correct description.");
    Console.ReadLine();
}
catch (Exception ex)
{
    Console.WriteLine($"[CRITICAL] Execution failed: {ex.Message}");
}
