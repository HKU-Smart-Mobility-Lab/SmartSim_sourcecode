import csv
import pandas as pd

# Read the train data CSV file
train_data = pd.read_csv('../../Output/0-trainLog_2025-02-12.csv')

# Read the station data CSV file
station_data = pd.read_csv('./MTR_Service_Network.csv')

# Create a dictionary to store station information
station_info = {}
for _, row in station_data.iterrows():
    station_info[row['Station Code']] = {
        'Lat': row['Lat'],
        'Lng': row['Lng']
    }

# Function to add lat and lng for a station


def add_lat_lng(row, station_type):
    station_code = row[f'{station_type} Station']
    if station_code in station_info:
        row[f'{station_type} Station Lat'] = station_info[station_code]['Lat']
        row[f'{station_type} Station Lng'] = station_info[station_code]['Lng']
    else:
        row[f'{station_type} Station Lat'] = None
        row[f'{station_type} Station Lng'] = None
    return row


# Add lat and lng for current and next stations
train_data = train_data.apply(lambda row: add_lat_lng(row, 'Current'), axis=1)
train_data = train_data.apply(lambda row: add_lat_lng(row, 'Next'), axis=1)

# Save the updated data to a new CSV file
train_data.to_csv('../../Output/updated_train_data.csv', index=False)

print("Updated CSV file has been created: updated_train_data.csv")
