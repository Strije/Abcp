package com.example.myapplication

import com.example.myapplication.abcp.GarageCar
import com.example.myapplication.abcp.garageKey
import com.example.myapplication.abcp.parseGarage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Гараж ABCP: все поля карточки, машины без идентификаторов и совместимость со старыми избранным/openCar. */
class GarageTest {

    @Test
    fun fullAbcpCardKeepsAllFields() {
        val json = """
            [
              {
                "id": 123456,
                "name": "Subaru Forester SJ",
                "comment": "Семейная машина",
                "year": 2014,
                "vin": "JF1SJGD63EG012345",
                "frame": "SJGD63",
                "mileage": 185000,
                "manufacturerId": 10,
                "manufacturer": "Subaru",
                "modelId": 20,
                "model": "Forester",
                "modificationId": 30,
                "modification": "2.5 CVT",
                "vehicleRegPlate": "А123ВС77"
              }
            ]
        """
        val car = parseGarage(json).single()
        assertEquals("123456", car.id)
        assertEquals("Subaru Forester SJ", car.title)
        assertEquals("Семейная машина", car.comment)
        assertEquals("2014", car.year)
        assertEquals("JF1SJGD63EG012345", car.vin)
        assertEquals("SJGD63", car.frame)
        assertEquals("185000", car.mileage)
        assertEquals("Subaru", car.brand)
        assertEquals("Forester", car.model)
        assertEquals("2.5 CVT", car.modification)
        assertEquals("А123ВС77", car.plate)
        assertEquals(listOf("JF1SJGD63EG012345", "SJGD63", "А123ВС77"), car.identifiers)
        assertEquals("JF1SJGD63EG012345", car.key)
        assertEquals("JF1SJGD63EG012345", car.query)
        assertTrue(car.canPick)
    }

    @Test
    fun dataEnvelopeAndCaseInsensitiveKeysWork() {
        val json = """
            {"data":[
              {"ID":"7","Name":"Kia Rio","VIN":"","Year":"2019","Body":"Z600123456",
               "Plate":"М456ОР77","Manufacturer":"Kia","MODIFICATION":"1.6 AT"}
            ]}
        """
        val car = parseGarage(json).single()
        assertEquals("7", car.id)
        assertEquals("Kia Rio", car.title)
        assertEquals("", car.vin)
        assertEquals("Z600123456", car.frame)
        assertEquals("М456ОР77", car.plate)
        assertEquals("Kia", car.brand)
        assertEquals("1.6 AT", car.modification)
        assertEquals("2019", car.year)
        // Без VIN основной идентификатор — кузов, в подбор и избранное идёт он
        assertEquals("Z600123456", car.key)
        assertEquals("Z600123456", car.query)
        assertEquals(listOf("Z600123456", "М456ОР77"), car.identifiers)
    }

    @Test
    fun oldShortFormatStillParsed() {
        val car = parseGarage("""[{"vin":"XW8ZZZ5NZEG123456","title":"VW Tiguan","id":"15"}]""").single()
        assertEquals("XW8ZZZ5NZEG123456", car.vin)
        assertEquals("VW Tiguan", car.title)
        assertEquals("15", car.id)
        assertEquals("", car.frame)
        assertEquals("", car.plate)
        assertEquals("XW8ZZZ5NZEG123456", car.key)
        assertEquals("XW8ZZZ5NZEG123456", car.query)
        assertTrue(car.canPick)
    }

    @Test
    fun legacyFavoriteAndOpenCarStillMatchForFrameAndPlateCars() {
        // Старый разбор клал кузов или госномер в vin, туда же смотрели избранное и openCar.
        // Новый ключ и строка подбора для такой машины должны совпасть со старым сохранённым значением.
        val oldFrame = "SJGD63"
        val oldPlate = "А123ВС77"
        val frameCar = parseGarage("""[{"id":"1","frame":"$oldFrame","name":"Subaru"}]""").single()
        val plateCar = parseGarage("""[{"id":"2","vehicleRegPlate":"$oldPlate","name":"Машина"}]""").single()

        assertEquals("", frameCar.vin)
        assertEquals(oldFrame, frameCar.frame)
        assertEquals(oldFrame, frameCar.key)
        assertEquals(oldFrame, frameCar.query)

        assertEquals("", plateCar.vin)
        assertEquals(oldPlate, plateCar.plate)
        assertEquals(oldPlate, plateCar.key)
        assertEquals(oldPlate, plateCar.query)
    }

    @Test
    fun identifierPriorityIsVinThenFrameThenPlateThenId() {
        val all = GarageCar(vin = "VIN1", frame = "FRAME1", plate = "PLATE1", id = "1")
        assertEquals(listOf("VIN1", "FRAME1", "PLATE1"), all.identifiers)
        assertEquals("VIN1", all.key)
        assertEquals("VIN1", all.query)

        val frameAndPlate = GarageCar(frame = "FRAME2", plate = "PLATE2", id = "2")
        assertEquals(listOf("FRAME2", "PLATE2"), frameAndPlate.identifiers)
        assertEquals("FRAME2", frameAndPlate.key)
        assertEquals("FRAME2", frameAndPlate.query)

        val plateOnly = GarageCar(plate = "PLATE3", id = "3")
        assertEquals("PLATE3", plateOnly.key)
        assertEquals("PLATE3", plateOnly.query)
        assertTrue(plateOnly.canPick)

        val noIds = GarageCar(id = "42")
        assertTrue(noIds.identifiers.isEmpty())
        assertFalse(noIds.canPick)
        assertEquals("42", noIds.key)
        assertEquals("", noIds.query)
    }

    @Test
    fun legacyThreeArgumentConstructorStillWorks() {
        val car = GarageCar("XW8ZZZ5NZEG123456", "VW Tiguan", "15")
        assertEquals("XW8ZZZ5NZEG123456", car.vin)
        assertEquals("VW Tiguan", car.title)
        assertEquals("15", car.id)
        assertEquals("", car.frame)
        assertEquals("", car.comment)
    }

    @Test
    fun carWithoutIdentifiersStaysVisibleAndKeepsExtraFields() {
        val json = """
            [
              {"id":"55","manufacturer":"LADA","model":"Vesta","year":"2021",
               "mileage":"45000","comment":"Добавлена на сайте без VIN"}
            ]
        """
        val car = parseGarage(json).single()
        assertEquals("55", car.id)
        assertEquals("LADA Vesta 2021", car.title)
        assertEquals("LADA", car.brand)
        assertEquals("Vesta", car.model)
        assertEquals("2021", car.year)
        assertEquals("45000", car.mileage)
        assertEquals("Добавлена на сайте без VIN", car.comment)
        assertEquals("", car.vin)
        assertEquals("", car.frame)
        assertEquals("", car.plate)
        assertFalse(car.canPick)
        assertEquals("55", car.key)
        assertEquals("", car.query)
    }

    @Test
    fun emptyAndNullValuesAreSkippedAndTextTrimmed() {
        val json = """
            [
              {"id":"9","name":"  Kia Rio  ","vin":"   ","frame":null,
               "model":"null","vehicleRegPlate":" А123ВС77 ","comment":""}
            ]
        """
        val car = parseGarage(json).single()
        assertEquals("Kia Rio", car.title)
        assertEquals("", car.vin)
        assertEquals("", car.frame)
        assertEquals("", car.model)
        assertEquals("", car.comment)
        assertEquals("А123ВС77", car.plate)
        assertEquals("А123ВС77", car.key)
    }

    @Test
    fun brokenEntriesAreSkippedWithoutLosingOtherCars() {
        val json = """
            [
              null, "строка", 5, {},
              {"id":"","name":"","vin":""},
              {"id":"1","vin":"XW8ZZZ5NZEG123456"}
            ]
        """
        val cars = parseGarage(json)
        assertEquals(1, cars.size)
        assertEquals("XW8ZZZ5NZEG123456", cars.single().vin)
    }

    @Test
    fun emptyArrayGivesNoCarsAndUnexpectedRootFails() {
        assertTrue(parseGarage("[]").isEmpty())
        assertTrue(runCatching { parseGarage("""{"status":500}""") }.isFailure)
    }

    @Test
    fun garageKeyNormalizesCaseSpacesAndPunctuation() {
        assertEquals("AB12C", garageKey(" ab 12-c "))
    }
}
